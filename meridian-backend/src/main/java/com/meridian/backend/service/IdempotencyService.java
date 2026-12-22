package com.meridian.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meridian.backend.exception.IdempotencyKeyReusedException;
import com.meridian.backend.exception.InvalidRequestException;
import com.meridian.backend.model.IdempotencyKey;
import com.meridian.backend.model.User;
import com.meridian.backend.repository.IdempotencyKeyRepository;
import com.meridian.backend.repository.PortfolioRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Makes a request that moves money safe to send twice.
 *
 * If the connection drops after an order is placed but before the answer arrives, the browser can't tell whether it
 * worked. It sends the same request again with the same Idempotency-Key, and gets the first answer back instead of a
 * second order.
 *
 * The answer is saved in the SAME transaction as the money, so there is never one without the other: a request that
 * failed or was cut off by a crash leaves no key behind, and trying it again simply does it.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    /** A repeat is recognised for at least this long; after that the key is cleared away and counts as new. */
    public static final Duration KEPT_FOR = Duration.ofDays(1);

    private final IdempotencyKeyRepository keys;
    private final PortfolioRepository portfolios;
    private final ObjectMapper json;
    private final Clock clock;

    public IdempotencyService(IdempotencyKeyRepository keys, PortfolioRepository portfolios, ObjectMapper json, Clock clock) {
        this.keys = keys;
        this.portfolios = portfolios;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Does the work once per key. Without a key the work is simply done.
     *
     * @param action  what is being done, including the id it is done to, so one key can't be used for two things
     * @param request what the user asked for; the same key with a different request is refused
     */
    @Transactional
    public <T> T once(User user, String key, String action, Object request, Class<T> answerType, Supplier<T> work) {
        if (key == null) return work.get();
        if (key.isBlank()) throw new InvalidRequestException("Idempotency-Key must not be empty");

        // The lock every money path takes first. Two copies arriving together queue here, so the second one looks for the
        // key only after the first has committed. Looking before locking would let both through. (An account whose
        // portfolio doesn't exist yet has nothing to lock; there the unique key stops the second copy.)
        portfolios.findByUserIdForUpdate(user.getId());

        String keyHash = sha256(key);
        String requestHash = sha256(action + "\n" + write(request));
        Optional<IdempotencyKey> earlier = keys.findByUserIdAndKeyHash(user.getId(), keyHash);
        if (earlier.isPresent()) {
            if (!earlier.get().getRequestHash().equals(requestHash)) throw new IdempotencyKeyReusedException();
            log.info("Repeated request for user {} ({}): sent the first answer again", user.getId(), action);
            return read(earlier.get().getResponse(), answerType);
        }

        T answer = work.get();
        keys.save(new IdempotencyKey(user, keyHash, requestHash, write(answer), clock.instant()));
        return answer;
    }

    @Transactional
    public int forgetOld() {
        return keys.deleteOlderThan(clock.instant().minus(KEPT_FOR));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not store the request", e);
        }
    }

    private <T> T read(String stored, Class<T> type) {
        try {
            return json.readValue(stored, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read the stored answer", e);
        }
    }

    private static String sha256(String text) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
