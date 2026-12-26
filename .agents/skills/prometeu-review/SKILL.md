---
name: prometeu-review
description: "Review a Prometeu change for actionable defects, contract regressions and missing evidence."
---

# Review

Given a diff and its intended behavior, inspect the changed code and enough surrounding producer, consumer and test context to assess consequences. Combine this method with the relevant domain skill; focus on defects introduced by the change, not speculative style preferences. Do not edit the implementation unless explicitly assigned that task.

Return actionable findings first, each with severity, precise file and line, trigger, impact and supporting evidence. Label uncertainties and say when a suspected defect could not be verified. Report the scope and checks actually performed, including when no findings were found. For example, review an Arena lifecycle change against the native state owner and cleanup path described by [Studio development](../prometeu-studio-development/SKILL.md), rather than assuming a wrapper owns the native resource.
