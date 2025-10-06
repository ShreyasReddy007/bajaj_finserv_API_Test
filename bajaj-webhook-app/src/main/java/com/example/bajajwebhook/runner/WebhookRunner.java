package com.example.bajajwebhook.runner;

import com.example.bajajwebhook.dto.GenerateWebhookResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.RestTemplate;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

@Component
public class WebhookRunner implements CommandLineRunner {
    private final Logger logger = LoggerFactory.getLogger(WebhookRunner.class);
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${app.name}")
    private String name;

    @Value("${app.regNo}")
    private String regNo;

    @Value("${app.email}")
    private String email;

    @Value("${app.generate-url}")
    private String generateUrl;

    @Value("${app.test-url}")
    private String testUrl;

    @Value("${app.auth.useBearer:false}")
    private boolean useBearer;

    public WebhookRunner(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    @Override
    public void run(String... args) throws Exception {
        logger.info("Starting webhook flow. Name={}, regNo={}, email={}", name, regNo, email);

        Map<String, String> requestMap = new HashMap<>();
        requestMap.put("name", name);
        requestMap.put("regNo", regNo);
        requestMap.put("email", email);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, String>> request = new HttpEntity<>(requestMap, headers);

        logger.info("Calling generateWebhook POST -> {}", generateUrl);
        ResponseEntity<JsonNode> generateResp =
                restTemplate.postForEntity(generateUrl, request, JsonNode.class);

        if (!generateResp.getStatusCode().is2xxSuccessful() || generateResp.getBody() == null) {
            logger.error("generateWebhook failed: status={}, body={}",
                    generateResp.getStatusCode(), generateResp.getBody());
            return;
        }

        JsonNode body = generateResp.getBody();
        String webhook = optionalText(body, "webhook");
        String accessToken = optionalText(body, "accessToken");

        if (webhook == null) webhook = optionalText(body, "webhookUrl");
        if (accessToken == null) accessToken = optionalText(body, "access_token");

        if (webhook == null || accessToken == null) {
            logger.error("Missing webhook or accessToken in generateWebhook response: {}", body.toString());
            return;
        }

        logger.info("Received webhook={}, accessToken=[{} chars]", webhook, accessToken.length());

        int lastTwo = getLastTwoDigitsFromRegNo(regNo);
        boolean isOdd = (lastTwo % 2) == 1;
        logger.info("Extracted lastTwoDigits={} => {}", lastTwo, isOdd ? "ODD (Question 1)" : "EVEN (Question 2)");

        String resourceFile = isOdd ? "answer_odd.sql" : "answer_even.sql";
        String finalQuery = loadResourceFileAsString(resourceFile);
        if (finalQuery == null || finalQuery.trim().isEmpty()) {
            logger.warn("{} not found or empty. Using fallback query for testing.", resourceFile);
            finalQuery = isOdd ? "SELECT 1;" : "SELECT 2;";
        } else {
            logger.info("Loaded final SQL from classpath: {} ({} chars)", resourceFile, finalQuery.length());
        }

        Path out = Path.of("final-query.sql");
        Files.writeString(out, finalQuery, StandardCharsets.UTF_8);
        logger.info("Wrote final query to {}", out.toAbsolutePath());

        Map<String, String> submitBody = Map.of("finalQuery", finalQuery);

        HttpHeaders headers2 = new HttpHeaders();
        headers2.setContentType(MediaType.APPLICATION_JSON);
        String authValue = useBearer ? ("Bearer " + accessToken) : accessToken;
        headers2.set("Authorization", authValue);

        HttpEntity<Map<String, String>> submitRequest = new HttpEntity<>(submitBody, headers2);

        logger.info("Submitting finalQuery to testWebhook -> {}", testUrl);
        ResponseEntity<String> submitResp = restTemplate.postForEntity(testUrl, submitRequest, String.class);

        logger.info("testWebhook response: status={}, body={}", submitResp.getStatusCode(), submitResp.getBody());
        logger.info("Flow complete.");
    }

    private String optionalText(JsonNode node, String key) {
        JsonNode val = node.path(key);
        if (val.isMissingNode() || val.isNull()) return null;
        return val.asText();
    }

    private String loadResourceFileAsString(String resourceName) {
        try (InputStream is = new ClassPathResource(resourceName).getInputStream()) {
            return StreamUtils.copyToString(is, StandardCharsets.UTF_8);
        } catch (IOException e) {
            logger.warn("Could not load resource '{}': {}", resourceName, e.getMessage());
            return null;
        }
    }

    private int getLastTwoDigitsFromRegNo(String regNo) {
        if (regNo == null || regNo.isBlank()) return 0;
        String digitsOnly = regNo.replaceAll("\\D+", ""); // remove non-digits
        if (digitsOnly.isEmpty()) return 0;
        if (digitsOnly.length() == 1) return Character.getNumericValue(digitsOnly.charAt(0));
        String lastTwo = digitsOnly.substring(digitsOnly.length() - 2);
        try {
            return Integer.parseInt(lastTwo);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}