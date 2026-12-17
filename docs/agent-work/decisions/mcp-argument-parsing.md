# Shared argument parsing for MCP tools

Both tools receive arguments as Map<String, Object>.
Direct casts fail when clients send boolean or numeric
values as strings.

A package-private ToolArguments class keeps the conversion
rules in one place. Each invocation has its own reader,
which retains the first validation error.

Invalid input returns ToolResult.error with the argument
name and expected type, following the currency handling
introduced in #48.

Boolean parsing accepts explicit true and false values.
Numeric strings are parsed with BigDecimal and checked
for a finite double representation before scoring.

Existing defaults, currency validation and risk scoring
rules remain unchanged.