package com.neuralarc.service;

import com.neuralarc.model.TaxBracket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TaxBracketPersistenceTest {
    @TempDir
    Path tempDir;

    @Test
    void isNotSetUntilSaved() {
        assertEquals(TaxBracket.NOT_SET, new AppSettingsService(tempDir.resolve("a.db")).loadTaxBracket());
    }

    @Test
    void survivesARestart() throws IOException {
        Path db = tempDir.resolve("b.db");
        new AppSettingsService(db).saveTaxBracket(TaxBracket.LONG_15);

        assertEquals(TaxBracket.LONG_15, new AppSettingsService(db).loadTaxBracket());
    }

    @Test
    void unreadableValuesFallBackToNotSet() {
        assertEquals(TaxBracket.NOT_SET, TaxBracket.parse("99%"));
        assertEquals(TaxBracket.NOT_SET, TaxBracket.parse(null));
        assertEquals(TaxBracket.SHORT_32, TaxBracket.parse(" SHORT_32 "));
    }
}
