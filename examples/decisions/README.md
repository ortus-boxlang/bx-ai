# Decisions (`aiDecide()`, since 3.9.0)

Typed yes/no, choice and score questions answered with probabilities.

| Example | Shows |
|---|---|
| [01-basics.bxs](01-basics.bxs) | Questions, reading answers, `match()` |
| [02-decision-sets.bxs](02-decision-sets.bxs) | `AiDecisionSet` classes, pipelines, fallback, cache, consensus |
| [03-collections-and-routing.bxs](03-collections-and-routing.bxs) | `filter()`, `rank()`, `pick()`, `selectTools()`, `branch()` |
| [04-agent-guard.bxs](04-agent-guard.bxs) | `DecisionGuardMiddleware`, human review, shadow mode |
| [05-evals.bxs](05-evals.bxs) | Measuring a decision against labelled samples |

All run offline on the `mock` provider. To use a real one, set `DECISION_PROVIDER`
(`typesafe`, `novita`, `openrouter`, `perplexity`, `cloudflare` or `openai`) and its API key:

```bash
cd examples/decisions
DECISION_PROVIDER=typesafe TYPESAFE_API_KEY=... boxlang 01-basics.bxs
```
