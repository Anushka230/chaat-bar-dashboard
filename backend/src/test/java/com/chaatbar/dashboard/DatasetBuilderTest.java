package com.chaatbar.dashboard;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Reconciles the aggregates against totals computed independently from the same workbook with pandas. */
class DatasetBuilderTest {
    @Test
    @SuppressWarnings("unchecked")
    void aggregatesMatchWorkbook() throws Exception {
        Map<String, Object> ds;
        try (var in = new ClassPathResource("data/TheChaatBarData.xlsx").getInputStream()) { ds = DatasetBuilder.build(in, "t.xlsx"); }
        var daily = (Map<String, Map<String, Object>>) ds.get("daily");
        double gross = 0; int paid = 0, cx = 0;
        for (var d : daily.values()) { gross += ((Number) d.get("gross")).doubleValue(); paid += ((Number) d.get("n")).intValue(); cx += ((Number) d.get("cx")).intValue(); }
        assertEquals(17738, paid);
        assertEquals(393428.48, gross, 1.0);
        assertEquals(619, cx);
        assertEquals(368, daily.size());
        String dump = System.getProperty("dataset.dump");   // mvn test -Ddataset.dump=path : export the snapshot shipped with the frontend
        if (dump != null) java.nio.file.Files.write(java.nio.file.Path.of(dump), new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsBytes(ds));
        assertEquals("2025-05-07", ((Map<String, Object>) ds.get("meta")).get("first"));
    }
}
