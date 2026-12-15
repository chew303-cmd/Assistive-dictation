package com.assistive.backend.practice;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class TextbookSeeder implements ApplicationRunner {
    private final TextbookCatalogService catalog;

    public TextbookSeeder(TextbookCatalogService catalog) {
        this.catalog = catalog;
    }

    @Override
    public void run(ApplicationArguments args) {
        catalog.seedIfEmpty();
        catalog.fillWritingSupplements();
    }
}
