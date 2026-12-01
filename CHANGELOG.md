# Changelog

Versions are `YYYY.M.N`: the year and month of the build and the CI run
number, so every build has its own version. Each successful CI build on
`main` is published as a pre-release on the
[releases page](https://github.com/zell-lang/zell-idea-plugin/releases).
The release notes and the plugin's change notes are taken from the
**Unreleased** section below, followed by the commits since the previous
release. Move entries under a dated heading when cutting a stable release.

## Unreleased

### Added
- Date-based plugin versions (`YYYY.M.N`) and a GitHub pre-release with the installable zip for every CI build on `main`
- Code › Reformat Code and Reformat on save with `zell fmt` in every IDE
- Auto-closing quotes and raw strings, indentation on Enter, TODO view, spellchecking, breadcrumbs
- Zell icon on package manifests; the language server in the status bar's Language Services widget
- Editor banner with Download and Settings when the toolchain is missing; tool versions on the settings page
- New file kinds (main program, test file), Surround With `try … catch`, postfix `.var` and `.return`
- DAP debugger for Zell run configurations and individual tests (`zell test --debug --wait`): line breakpoints with conditions, all Zell hit-condition forms and log messages, tasks as threads, stack, variable inspection and scalar edits, Evaluate, stepping, and Run to Cursor (in-process debug agent)
- Sync the grammar, generated parser and PSI corpus to the Zell commit pinned in `gradle.properties`.
- Go to Implementation (`Ctrl+Alt+B`) for interfaces, their methods and types through `textDocument/implementation`, which the platform LSP client does not make; Ctrl+click on an interface name falls back to its implementations when the server has no definition for it
- "Go to Implementations" in Alt+Enter on an interface or its method, and gutter icons "implements Shape" / "implemented by Circle, Rect" from the server's type hierarchy, cached per file

### Changed
- Preserve red error highlighting for compiler errors tagged as unused code.
- Enable Zell semantic identifier colors through the platform LSP customization API on build 261.
- The toolchain is detected in `~/.zell/bin` (`$ZELL_HOME/bin`), the flat layout the installers now use, instead of `~/.zell/toolchain/current/bin`

## 2026.10.0

### Added
- Syntax highlighting, brace matching, commenting, folding, structure view and Go to Symbol for `.zl` files
- `zell-lsp` hosting through the platform LSP API: diagnostics, navigation, hover, completion, rename, code actions, formatting
- Run configurations for `zell run`, `zell build` and `zell test` with a test tree and console links
- Live templates, File › New › Zell File and the New Project wizard
