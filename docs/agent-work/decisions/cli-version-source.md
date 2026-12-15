# CLI version source

Read the existing JAR manifest rather than adding a second version resource or synchronising another constant at build time. Use picocli's version provider because the manifest value is only available at runtime. Unpackaged runs use `dev`, and `init --regulus-version` can override the generated project's version.
