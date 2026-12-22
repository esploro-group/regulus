package group.esploro.regulus.agents.mcp.server.tools;

import group.esploro.regulus.agents.mcp.McpTool;
import group.esploro.regulus.agents.mcp.server.McpServer.ToolHandler;
import group.esploro.regulus.agents.mcp.server.McpServer.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.*;

/**
 * Risk scoring tool for transaction analysis.
 * Calculates risk scores based on transaction attributes and patterns.
 *
 * <p>Illustrative only: a demonstration scorer for the MCP server, not a validated AML or
 * sanctions model. Methodology and limitations:
 * <a href="https://docs.esploro.group/regulus/reference/risk-score/">risk_score MCP tool</a>
 * ({@code documentation/docs/reference/risk-score.md}).
 */
public class RiskScoringTool implements ToolHandler {

    private static final Logger log = LoggerFactory.getLogger(RiskScoringTool.class);

    // Illustrative rates, expressed as GBP per unit of the transaction currency.
    private static final Map<String, Double> GBP_RATES = Map.of(
        "GBP", 1.0, "EUR", 0.86, "USD", 0.79, "CHF", 0.90, "JPY", 0.0053
    );

    // Risk thresholds
    private static final double HIGH_AMOUNT_GBP = 10000.0;
    private static final double VERY_HIGH_AMOUNT_GBP = 50000.0;

    // High-risk countries (sanctions-sensitive)
    private static final Set<String> HIGH_RISK_COUNTRIES = Set.of(
        "KP", "IR", "SY", "CU", "VE", "RU", "BY"
    );

    // Medium-risk countries
    private static final Set<String> MEDIUM_RISK_COUNTRIES = Set.of(
        "AE", "PA", "MT", "CY", "VG", "KY", "JE", "GG", "IM"
    );

    /**
     * Get the tool definition for registration.
     */
    public static McpTool getToolDefinition(String serverUrl) {
        return McpTool.builder()
            .name("risk_score")
            .description("Calculates risk score for financial transactions. " +
                "Analyzes amount, currency, counterparty, geography, and patterns " +
                "to produce a risk assessment with score (0-100) and risk level.")
            .serverUrl(serverUrl)
            .inputSchema(Map.of(
                "type", "object",
                "properties", Map.of(
                    "transactionId", Map.of(
                        "type", "string",
                        "description", "Unique transaction identifier"
                    ),
                    "amount", Map.of(
                        "type", "number",
                        "description", "Transaction amount"
                    ),
                    "currency", Map.of(
                        "type", "string",
                        "description", "ISO 4217 currency code (e.g., GBP, USD, EUR)"
                    ),
                    "senderCountry", Map.of(
                        "type", "string",
                        "description", "ISO 3166-1 alpha-2 sender country code"
                    ),
                    "receiverCountry", Map.of(
                        "type", "string",
                        "description", "ISO 3166-1 alpha-2 receiver country code"
                    ),
                    "paymentType", Map.of(
                        "type", "string",
                        "description", "Type of payment (SEPA, SWIFT, FASTER_PAYMENTS, etc.)"
                    ),
                    "isFirstTransaction", Map.of(
                        "type", "boolean",
                        "description", "Whether this is the first transaction with this counterparty"
                    ),
                    "customerSegment", Map.of(
                        "type", "string",
                        "description", "Customer segment (RETAIL, BUSINESS, CORPORATE, PB)"
                    )
                ),
                "required", List.of("transactionId", "amount", "currency")
            ))
            .build();
    }

    @Override
    public ToolResult handle(Map<String, Object> arguments) {
        ToolArguments args = new ToolArguments(arguments);

        String transactionId = args.string("transactionId");
        Number amountNum = args.number("amount");
        String currency = args.string("currency");

        if (args.error() != null) {
            return args.error();
        }

        if (transactionId == null || amountNum == null || currency == null) {
            return ToolResult.error("transactionId, amount, and currency are required");
        }

        double amount = amountNum.doubleValue();
        if (amount < 0) {
            return ToolResult.error("amount must not be negative");
        }

        String code = currency.toUpperCase(Locale.ROOT);
        Double rate = GBP_RATES.get(code);
        if (rate == null) {
            try {
                Currency.getInstance(code);
            } catch (IllegalArgumentException e) {
                return ToolResult.error("currency '" + code + "' is not an ISO 4217 code");
            }
            return ToolResult.error("no FX rate for " + code + "; supported: " +
                String.join(", ", new TreeSet<>(GBP_RATES.keySet())));
        }

        String senderCountry = args.string("senderCountry", "GB");
        String receiverCountry = args.string("receiverCountry", "GB");
        String paymentType = args.string("paymentType", "UNKNOWN");
        boolean isFirstTransaction = args.bool("isFirstTransaction", false);
        String customerSegment = args.string("customerSegment", "RETAIL");

        if (args.error() != null) {
            return args.error();
        }

        log.info("Calculating risk score for transaction: {} amount={} {}",
            transactionId, amount, currency);

        try {
            RiskAssessment assessment = calculateRisk(
                transactionId, amount, currency, amount * rate,
                senderCountry, receiverCountry, paymentType,
                isFirstTransaction, customerSegment
            );
            return ToolResult.success(assessment.toMap());
        } catch (Exception e) {
            log.error("Risk calculation error: {}", e.getMessage(), e);
            return ToolResult.error("Risk calculation failed: " + e.getMessage());
        }
    }

    private RiskAssessment calculateRisk(
            String transactionId, double amount, String currency, double amountGbp,
            String senderCountry, String receiverCountry, String paymentType,
            boolean isFirstTransaction, String customerSegment) {

        List<RiskFactor> factors = new ArrayList<>();
        double totalScore = 0;

        // Amount risk
        if (amountGbp >= VERY_HIGH_AMOUNT_GBP) {
            factors.add(new RiskFactor("amount", "VERY_HIGH_AMOUNT", 30,
                "Transaction amount exceeds £50,000 threshold"));
            totalScore += 30;
        } else if (amountGbp >= HIGH_AMOUNT_GBP) {
            factors.add(new RiskFactor("amount", "HIGH_AMOUNT", 20,
                "Transaction amount exceeds £10,000 threshold"));
            totalScore += 20;
        } else if (amountGbp >= 5000) {
            factors.add(new RiskFactor("amount", "ELEVATED_AMOUNT", 10,
                "Transaction amount above £5,000"));
            totalScore += 10;
        }

        // Geographic risk - sender
        if (HIGH_RISK_COUNTRIES.contains(senderCountry.toUpperCase(Locale.ROOT))) {
            factors.add(new RiskFactor("geography", "HIGH_RISK_SENDER_COUNTRY", 35,
                "Sender country is high-risk: " + senderCountry));
            totalScore += 35;
        } else if (MEDIUM_RISK_COUNTRIES.contains(senderCountry.toUpperCase(Locale.ROOT))) {
            factors.add(new RiskFactor("geography", "MEDIUM_RISK_SENDER_COUNTRY", 15,
                "Sender country is medium-risk: " + senderCountry));
            totalScore += 15;
        }

        // Geographic risk - receiver
        if (HIGH_RISK_COUNTRIES.contains(receiverCountry.toUpperCase(Locale.ROOT))) {
            factors.add(new RiskFactor("geography", "HIGH_RISK_RECEIVER_COUNTRY", 35,
                "Receiver country is high-risk: " + receiverCountry));
            totalScore += 35;
        } else if (MEDIUM_RISK_COUNTRIES.contains(receiverCountry.toUpperCase(Locale.ROOT))) {
            factors.add(new RiskFactor("geography", "MEDIUM_RISK_RECEIVER_COUNTRY", 15,
                "Receiver country is medium-risk: " + receiverCountry));
            totalScore += 15;
        }

        // Cross-border risk
        if (!senderCountry.equalsIgnoreCase(receiverCountry)) {
            factors.add(new RiskFactor("geography", "CROSS_BORDER", 5,
                "Cross-border transaction"));
            totalScore += 5;
        }

        // First transaction risk
        if (isFirstTransaction) {
            factors.add(new RiskFactor("relationship", "FIRST_TRANSACTION", 10,
                "First transaction with this counterparty"));
            totalScore += 10;
        }

        // Payment type risk
        if ("SWIFT".equalsIgnoreCase(paymentType)) {
            factors.add(new RiskFactor("payment_type", "SWIFT_PAYMENT", 5,
                "SWIFT international payment"));
            totalScore += 5;
        }

        // Cap score at 100
        int finalScore = (int) Math.min(100, Math.max(0, totalScore));

        // Determine risk level
        String riskLevel;
        String recommendation;
        if (finalScore >= 70) {
            riskLevel = "HIGH";
            recommendation = "MANUAL_REVIEW";
        } else if (finalScore >= 40) {
            riskLevel = "MEDIUM";
            recommendation = "ENHANCED_MONITORING";
        } else {
            riskLevel = "LOW";
            recommendation = "PROCEED";
        }

        return new RiskAssessment(
            transactionId,
            finalScore,
            riskLevel,
            recommendation,
            factors,
            Map.of(
                "amountGbp", amountGbp,
                "originalAmount", amount,
                "currency", currency,
                "customerSegment", customerSegment,
                "calculatedAt", Instant.now().toString()
            )
        );
    }

    // Risk factor record
    private record RiskFactor(
        String category,
        String code,
        int score,
        String description
    ) {
        Map<String, Object> toMap() {
            return Map.of(
                "category", category,
                "code", code,
                "score", score,
                "description", description
            );
        }
    }

    // Risk assessment result
    private record RiskAssessment(
        String transactionId,
        int score,
        String riskLevel,
        String recommendation,
        List<RiskFactor> factors,
        Map<String, Object> metadata
    ) {
        Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("transactionId", transactionId);
            map.put("score", score);
            map.put("riskLevel", riskLevel);
            map.put("recommendation", recommendation);
            map.put("factors", factors.stream().map(RiskFactor::toMap).toList());
            map.put("metadata", metadata);
            return map;
        }
    }
}
