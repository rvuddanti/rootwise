package dev.rootwise.incident.adapters.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ReportCsvTest {

    @Test
    void quotesPerRfc4180() {
        assertThat(ReportController.csvField("plain")).isEqualTo("plain");
        assertThat(ReportController.csvField("a,b")).isEqualTo("\"a,b\"");
        assertThat(ReportController.csvField("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(ReportController.csvField(null)).isEmpty();
    }

    @Test
    void neutralisesSpreadsheetFormulas() {
        // Hypothesis titles come from an LLM that read attacker-influenced logs.
        assertThat(ReportController.csvField("=HYPERLINK(\"http://evil\")")).startsWith("\"'=HYPERLINK");
        assertThat(ReportController.csvField("+1+1")).isEqualTo("'+1+1");
        assertThat(ReportController.csvField("@SUM(A1)")).isEqualTo("'@SUM(A1)");
        assertThat(ReportController.csvField(new BigDecimal("-1.5"))).isEqualTo("-1.5"); // real numbers untouched
    }
}
