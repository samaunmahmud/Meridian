package com.meridian.backend.scheduler;

import com.meridian.backend.service.BooksCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Every night, checks that each balance equals what its history adds up to. A difference is logged as an error.
@ConditionalOnProperty(prefix = "meridian.scheduling", name = "enabled", havingValue = "true", matchIfMissing = true)
@Component
public class BooksCheckScheduler {

    private static final Logger log = LoggerFactory.getLogger(BooksCheckScheduler.class);

    private final BooksCheck books;

    public BooksCheckScheduler(BooksCheck books) {
        this.books = books;
    }

    @Scheduled(cron = "${books-check.cron:0 15 4 * * *}")
    public void checkBooks() {
        int wrong = books.checkAll();
        if (wrong == 0) log.info("Books check: every portfolio matches its history");
        else log.error("Books check: {} portfolios do not match their history", wrong);
    }
}
