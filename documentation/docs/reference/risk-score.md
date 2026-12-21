# `risk_score` MCP tool

!!! warning "A demonstration scorer, not a validated model"
    `risk_score` shows how a scoring tool plugs into the Regulus MCP server. It is **not** a
    validated AML, fraud or sanctions model, and it must not be used for sanctions screening or to
    make decisions about customers. Its country lists have no source or review date, its exchange
    rates are fixed and illustrative, and its points have never been calibrated or back-tested.
    See [Limitations](#limitations).

Source: [`RiskScoringTool`](https://github.com/esploro-group/regulus/blob/main/platform/starters/regulus-ai-agents-spring-boot-starter/src/main/java/group/esploro/regulus/agents/mcp/server/tools/RiskScoringTool.java)
(`calculateRisk` computes the score; `handle` validates the arguments and converts the amount).
Everything below is read from that class.

## Limitations

- **Static country lists.** The "high-risk" and "medium-risk" sets are hard-coded, with no source,
  owner or review date. They are not a sanctions list and are not kept in step with any
  official list (OFSI, OFAC, UN, EU or FATF).
- **Fixed, illustrative FX rates.** Five currencies are converted to GBP at constant rates in the
  code. Any other currency is rejected. The rates are not updated, so the amount bands drift
  as real rates move.
- **No customer or behavioural data.** The score looks at one transaction on its own: no customer
  history, velocity, typologies, counterparty screening or adverse media. `customerSegment` is
  accepted and echoed back, but it does not change the score.
- **No calibration or outcome testing.** The point values and thresholds are round numbers chosen
  for the example. Nobody has measured how often a `HIGH` score is a real problem, or how many
  real problems score `LOW`.
- **Additive and capped.** Factors are simply added and capped at 100, so it cannot express that
  two factors together matter more (or less) than their sum.

## Inputs

| Argument | Type | Required | Default | Used in the score |
| --- | --- | --- | --- | --- |
| `transactionId` | string | yes | | no (echoed back) |
| `amount` | number | yes | | yes, after conversion to GBP |
| `currency` | string, ISO 4217 | yes | | yes: must be one of the five in the [rate table](#currency-conversion) |
| `senderCountry` | string, ISO 3166-1 alpha-2 | no | `GB` | yes |
| `receiverCountry` | string, ISO 3166-1 alpha-2 | no | `GB` | yes |
| `paymentType` | string | no | `UNKNOWN` | only `SWIFT` adds points |
| `isFirstTransaction` | boolean | no | `false` | yes |
| `customerSegment` | string | no | `RETAIL` | no (echoed in `metadata`) |

Country codes, the currency and `SWIFT` are matched case-insensitively. Missing required
arguments, a malformed argument or an unsupported currency return a tool error instead of a score.
A negative `amount` is rejected with a tool error (`amount must not be negative`).

## Currency conversion

`amountGbp = amount × rate`, with these rates (GBP per one unit of the currency), marked
"illustrative" in the code:

| Currency | Rate |
| --- | --- |
| GBP | 1.0 |
| EUR | 0.86 |
| USD | 0.79 |
| CHF | 0.90 |
| JPY | 0.0053 |

A valid ISO 4217 code outside this table returns `no FX rate for <code>; supported: CHF, EUR, GBP, JPY, USD`.
A string that is not an ISO 4217 code returns `currency '<code>' is not an ISO 4217 code`.

## Factors and points

Each factor that applies adds its points and is listed in `factors` with its `category`, `code`,
`score` and `description`.

| Category | Code | Points | Applies when |
| --- | --- | --- | --- |
| amount | `VERY_HIGH_AMOUNT` | 30 | `amountGbp` ≥ 50,000 |
| amount | `HIGH_AMOUNT` | 20 | 10,000 ≤ `amountGbp` < 50,000 |
| amount | `ELEVATED_AMOUNT` | 10 | 5,000 ≤ `amountGbp` < 10,000 |
| geography | `HIGH_RISK_SENDER_COUNTRY` | 35 | sender in the high-risk list |
| geography | `MEDIUM_RISK_SENDER_COUNTRY` | 15 | sender in the medium-risk list |
| geography | `HIGH_RISK_RECEIVER_COUNTRY` | 35 | receiver in the high-risk list |
| geography | `MEDIUM_RISK_RECEIVER_COUNTRY` | 15 | receiver in the medium-risk list |
| geography | `CROSS_BORDER` | 5 | sender and receiver differ |
| relationship | `FIRST_TRANSACTION` | 10 | `isFirstTransaction` is `true` |
| payment_type | `SWIFT_PAYMENT` | 5 | `paymentType` is `SWIFT` |

At most one amount factor applies, and at most one geography factor per side (high-risk wins).
The bands include their lower bound: exactly £10,000 is `HIGH_AMOUNT`.

Country lists, as in the code:

- **High-risk** (labelled "sanctions-sensitive" in the code): KP, IR, SY, CU, VE, RU, BY.
- **Medium-risk**: AE, PA, MT, CY, VG, KY, JE, GG, IM.

## Score, level and recommendation

`score` is the sum of the points, clamped to 0–100 and truncated to an integer. The largest
possible sum is 120 (30 + 35 + 35 + 5 + 10 + 5), so the cap matters.

| `score` | `riskLevel` | `recommendation` |
| --- | --- | --- |
| 70–100 | `HIGH` | `MANUAL_REVIEW` |
| 40–69 | `MEDIUM` | `ENHANCED_MONITORING` |
| 0–39 | `LOW` | `PROCEED` |

## Output

```json
{
  "transactionId": "tx-123",
  "score": 45,
  "riskLevel": "MEDIUM",
  "recommendation": "ENHANCED_MONITORING",
  "factors": [
    {"category": "amount", "code": "ELEVATED_AMOUNT", "score": 10, "description": "Transaction amount above £5,000"}
  ],
  "metadata": {
    "amountGbp": 9480.0,
    "originalAmount": 12000.0,
    "currency": "USD",
    "customerSegment": "RETAIL",
    "calculatedAt": "2026-12-16T11:40:00Z"
  }
}
```

(`factors` is shortened here; the full list for this input is in the worked example below.)

## Reproduce a score by hand

USD 12,000 from `GB` to `AE` over `SWIFT`, first transaction with this counterparty:

1. Convert: 12,000 × 0.79 = £9,480 → `ELEVATED_AMOUNT`, **10**.
2. Sender `GB` is in neither list: 0. Receiver `AE` is medium-risk → `MEDIUM_RISK_RECEIVER_COUNTRY`, **15**.
3. `GB` ≠ `AE` → `CROSS_BORDER`, **5**.
4. `isFirstTransaction` → `FIRST_TRANSACTION`, **10**.
5. `SWIFT` → `SWIFT_PAYMENT`, **5**.

Total 45 → `MEDIUM`, `ENHANCED_MONITORING`. The same payment in GBP (£12,000) would score
20 + 15 + 5 + 10 + 5 = 55, still `MEDIUM`.

## If you adapt it

This is guidance on what model-risk teams usually ask for (for example under PRA SS1/23 or
SR 11-7), not a claim that following it makes a scorer compliant. A scorer you put in front of
decisions would need, at least:

- **Data:** sourced, dated and owned reference data (country risk, sanctions lists, FX rates),
  with a review cycle, and the customer and behavioural inputs the decision really depends on.
- **Calibration:** point values and thresholds set from data, with the reasoning written down.
- **Outcome testing:** back-testing against known outcomes, and false-positive and
  false-negative rates per level.
- **Ongoing monitoring:** drift in inputs and score distributions, periodic revalidation, and
  a record of changes.
- **Sanctions screening** done by a dedicated screening system, never by a score like this one.
