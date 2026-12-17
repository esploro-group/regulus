package group.esploro.regulus.examples.adk.quickstart;

import java.util.Map;

/** The agent's one tool. */
public final class BankTools {

    public Map<String, Object> getBalance(String account) {
        return Map.of("account", account, "balance", 1200);
    }
}
