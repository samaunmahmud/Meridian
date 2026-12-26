package com.meridian.backend;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * The worked example the tail-risk arithmetic is held to: 600 fat-tailed days, and the figures
 * `tools/tail_risk_reference.py` works out from them in numpy and scipy.
 *
 * <p>It lives in `docs/tail/` rather than in this module's resources because the browser demo's copy of the same
 * arithmetic is checked against the same numbers (see `tailRisk.test.js`): one worked example, three implementations.
 * Tests run from the module directory, so the folder is one level up.
 */
public final class TailFixture {

    public static final Path FOLDER = Path.of("..", "docs", "tail");

    private TailFixture() {
    }

    /** The daily returns, oldest first, as fractions. */
    public static double[] returns() {
        Path file = FOLDER.resolve("returns.csv");
        try {
            return Files.readAllLines(file).stream().filter(l -> !l.isBlank())
                    .mapToDouble(Double::parseDouble).toArray();
        } catch (IOException e) {
            throw new IllegalStateException("missing fixture " + file.toAbsolutePath(), e);
        }
    }

    /** What the reference implementation says those days come to. */
    public static Properties expected() {
        Properties p = new Properties();
        Path file = FOLDER.resolve("expected.properties");
        try (Reader in = Files.newBufferedReader(file)) {
            p.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("missing fixture " + file.toAbsolutePath(), e);
        }
        return p;
    }
}
