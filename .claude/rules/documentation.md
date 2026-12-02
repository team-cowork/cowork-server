---
paths:
  - "**/*"
---

# Documentation and comments

- Maintain required project documents such as the license, contribution guide, and READMEs in their established locations and formats. Module READMEs keep the sections 역할, 스택, 포트, and 환경변수 in that order and follow the existing table layouts.
- Check what a maintainer can infer from the code, configuration, and scripts. Omit summaries of discoverable behavior. When a constraint or decision has lasting value and its reason would otherwise be lost, explain it in a short comment beside the code that depends on it. Keep ad hoc implementation notes out of standalone Markdown files and `docs/` directories.
- Write new or revised explanatory comments in English. Include the actual author's name or handle and the UTC time of writing once per comment, using `YYYY-MM-DDTHH:MM:SSZ`. Keep tool directives and published content in their required formats, including the Korean OpenAPI blocks in Applet's `conf/routes`.
- Mark temporary code such as a migration fallback, backfill, or data correction with an adjacent `TODO`. Name the code to remove and a verifiable removal condition. Once the condition holds, remove the temporary code and its TODO together. Keep committed versioned database migrations intact.

Use the file's native comment syntax.

```text
// The provider signs the original bytes, including whitespace. (alex, 2026-12-02T07:30:00Z)
// TODO(alex, 2026-12-02T07:30:00Z) Remove the legacy reader once all stored records have a schema version.
```
