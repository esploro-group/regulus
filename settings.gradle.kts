rootProject.name = "regulus"

include(
    // Bill of Materials
    "platform:regulus-ai-bom",

    // Core Libraries — canonical identity & adapter SPI (leaf module)
    "platform:core:regulus-ai-identity",
    "platform:core:regulus-ai-identity-bridge",

    // Core Libraries — existing
    "platform:core:regulus-ai-policy",
    "platform:core:regulus-ai-policy-language",
    "platform:core:regulus-ai-privacy",
    "platform:core:regulus-ai-kill-switch",
    "platform:core:regulus-ai-observability",
    "platform:core:regulus-ai-llm",
    "platform:core:regulus-ai-persistence",

    // Core Libraries — LangChain4j extension surface
    "platform:core:regulus-ai-langchain4j",

    // Core Libraries — ADK extension surface
    "platform:core:regulus-ai-adk-plugins",
    "platform:core:regulus-ai-adk-services",
    "platform:core:regulus-ai-adk-a2a",
    "platform:core:regulus-ai-compliance",

    // Core Libraries — Governance + GRC
    "platform:core:regulus-ai-governance",
    "platform:core:regulus-ai-grc-adapters",
    "platform:core:regulus-ai-model-registry",

    // Spring Boot Starters
    "platform:starters:regulus-ai-agents-spring-boot-starter",
    "platform:starters:regulus-ai-governance-starter",
    "platform:starters:regulus-ai-safety-starter",
    "platform:starters:regulus-ai-adk-spring-boot-starter",
    "platform:starters:regulus-ai-identity-oidc-spring-boot-starter",

    // Opt-in microbenchmarks
    "platform:benchmarks",

    // Gradle Plugin
    "platform:gradle-plugin:regulus-compliance-gradle-plugin",

    // CLI
    "platform:cli:regulus-cli",

    // Local control plane: the Regulus controls over HTTP for ADK agents in other languages
    "platform:server:regulus-server",

    // Examples — ADK-first
    "examples:adk-quickstart",
    "examples:adk-multi-agent-a2a",
    "examples:adk-vertex-agent-engine-deploy",

    // Examples — legacy (LangChain4j path, retained as alternative runtime)
    "examples:quickstart",
    "examples:agent-demo"
)
