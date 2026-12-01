package com.nexuspay.sourceips.iso20022;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/** Keeps the Swagger contract honest: it parses, and every XML sample in it passes its Nexus XSD. */
class OpenApiContractTest {

    private static final XsdValidator VALIDATOR = XsdValidator.load();

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contract() throws IOException {
        try (InputStream in = OpenApiContractTest.class.getResourceAsStream("/static/openapi.yaml")) {
            return new Yaml().load(in);
        }
    }

    /** Collects every application/xml example value under a node, recursively. */
    @SuppressWarnings("unchecked")
    private static void xmlExamples(Object node, String where, List<String[]> out) {
        if (node instanceof Map<?, ?> map) {
            Object xml = map.get("application/xml");
            if (xml instanceof Map<?, ?> media && media.get("examples") instanceof Map<?, ?> examples) {
                examples.forEach((name, ex) -> out.add(new String[] {where + " " + name, (String) ((Map<String, Object>) ex).get("value")}));
            }
            map.forEach((k, v) -> xmlExamples(v, where + "/" + k, out));
        } else if (node instanceof List<?> list) {
            list.forEach(v -> xmlExamples(v, where, out));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void contractParsesAndCoversTheFlows() throws IOException {
        Map<String, Object> doc = contract();
        assertEquals("3.1.0", doc.get("openapi"));
        Map<String, Object> paths = (Map<String, Object>) doc.get("paths");
        for (String p : List.of("/v1/quotes", "/v1/iso20022/acmt023", "/v1/iso20022/pacs008", "/v1/iso20022/pacs028",
                "/iso20022/acmt024", "/iso20022/pacs002", "/iso20022/admi002", "/v1/connectivity/heartbeat")) {
            assertTrue(paths.containsKey(p), p);
        }
    }

    @Test
    void everyXmlSampleIsValidAgainstItsXsd() throws IOException {
        List<String[]> examples = new ArrayList<>();
        xmlExamples(contract(), "", examples);
        assertTrue(examples.size() >= 10, "examples found: " + examples.size());
        for (String[] ex : examples) {
            // What a PSP sends us is in the inbound format; what NexusPay delivers (and we pass on) is outbound.
            Direction d = ex[0].contains("/v1/iso20022/") && ex[0].contains("requestBody") ? Direction.INBOUND : Direction.OUTBOUND;
            ValidationResult r = VALIDATOR.validate(ex[1].getBytes(StandardCharsets.UTF_8), d);
            assertTrue(r.valid(), ex[0] + " " + r.errors());
        }
    }
}
