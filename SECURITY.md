# Security policy

## Reporting a vulnerability

Please report security issues privately through GitHub's
[private vulnerability reporting](../../security/advisories/new) for this repository. Do not open a public issue.
Include steps to reproduce and the impact you expect. You should get an answer within a week.

## Scope notes

- EO Sentinel processes application logs. The runner masks personal data and secrets before anything leaves the
  runner machine (see [docs/architecture.md](docs/architecture.md#security-and-privacy)); a gap in that masking is
  a security issue.
- Log excerpts and selected source files are sent to the AI provider behind Claude Code. Make sure that is allowed
  for your data before enabling analysis.
- Never commit secrets. Configuration examples in this repository contain placeholders only.
