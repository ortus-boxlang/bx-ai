# 🎯 Decisions (`aiDecide`)

Decision models answer typed questions about a piece of content with probabilities. Use them to classify, gate, route and rank, where a chat model would be slow, costly and free text.

## Ask

```java
result = aiDecide(
    state    : message,
    questions: { isSpam: { type: "boolean", instructions: "Is this spam?" } },
    options  : { provider: "novita" }
)
result.isYes( "isSpam", 0.9 )
```

## Build once, run many times

```java
check = aiDecide()
    .provider( "novita" )
    .fallback( "openrouter" )
    .timeout( 5 )
    .cacheFor( 10 ) // minutes
    .yesNo( "isSpam", "Is this spam?" )
    .choice( "intent", "What do they want?", { sales: "Buy or pricing", support: "Help", other: "Anything else" } )
    .score( "urgency", "How urgent?", [ "low", "medium", "high" ] )

result = check.run( message )
result.getProbability( "isSpam" )
result.getChoice( "intent" )
result.getScore( "urgency" )
result.getConfidence( "intent" )
result.match( "isSpam" ).above( 0.9, () => drop() ).above( 0.5, () => review() ).otherwise( () => send() )

check.runAsync( message )
triage = check.transform( r => r.getChoice( "intent" ) ) // a runnable
```

## Decision sets

```java
class extends="bxModules.bxai.models.decisions.AiDecisionSet" {
    function configure(){
        yesNo( "isSpam", "Is this spam?" )
        choice( "intent", "What do they want?", [ "sales", "support", "other" ] )
    }
}
```

```java
aiDecide( new ContactTriage() ).run( message )
```

## Providers

| Provider     | Default model          | Key                                              | Images |
|--------------|------------------------|--------------------------------------------------|--------|
| `novita`     | `jev-1.14`             | `NOVITA_API_KEY`                                 | with `autotrust/jev-27b-vl` |
| `openrouter` | `~typesafe/jev-latest` | `OPENROUTER_API_KEY`                             | Yes |
| `typesafe`   | `jev-latest`           | `TYPESAFE_API_KEY`                               | Yes (beta) |
| `perplexity` | `pplx-decider-latest`  | `PERPLEXITY_API_KEY`                             | Yes |
| `cloudflare` | `clef`                 | `CLOUDFLARE_API_KEY`, `CLOUDFLARE_ACCOUNT_ID`    | Yes |
| `openai`     | `gpt-6-luna`           | `OPENAI_API_KEY`                                 | yes    |
| `mock`       |                        | none                                             | no     |

Module settings:

```json
"decisions": { "defaultProvider": "novita", "defaultModel": "", "defaultApiKey": "" }
```

OpenAI decisions use `options.decisionURL`, not `baseURL`: set it when you go through a proxy.

`fallback()` providers use their own default model and key. `consensus( [ "novita", "openrouter" ] )` asks all of them and averages the probabilities.

A question the provider refuses counts as not answered: reading it throws `DecisionUnanswered`.

## Images

```javascript
aiDecide().provider( "perplexity" )
	.image( "data:image/png;base64,..." )
	.yesNo( "damaged", "Is the item damaged?" )
	.run( "Return request photo" )
```

`image()` returns a copy of the decision, so each run sends only its own images. To give a decision set a fixed image, call `addImage()` in `configure()`.

A data URI works with every provider in the table above. A URL only works where the provider fetches it (OpenAI and some OpenRouter models). Perplexity, Cloudflare and TypeSafe fail with a clear error for a URL: the module never downloads it for you.

**TypeSafe images are in beta.** They are sent behind TypeSafe's `TypeSafe-Danger-Zone-Images` header, PNG and JPEG only, and may change.

Size and count limits differ per provider. Check theirs.

## Rate limits

`filter()`, `rank()` and `selectTools()` judge each item with its own request. At most 10 items are in flight at once:

```javascript
aiDecide().concurrency( 5 ).retries( 2 ).filter( messages, "Is this spam?" )
```

```javascript
// Module settings, for everything or for one provider
decisions : { concurrency : 10, retries : 3 },
providers : { perplexity : { decisions : { concurrency : 5 } } }
```

The call wins over the provider settings, which win over the decision settings. The limit applies to each call, so two calls running together can have twice as many requests in flight. With `consensus()` each item is one request per provider.

**Retries need BoxLang 1.20 or later.** A 429 or 503 is sent again up to 3 times, waiting as the `Retry-After` header says, else 1, 2 and 4 seconds, never more than 30. If the provider asks for longer, the request fails at once. On older versions each request is sent once. Retries apply to `run()` and the agent guard too, so a rate limited request is slow rather than failing fast: `retries( 0 )` turns them off.

## Second opinions and who answered

```java
triage = aiDecide().provider( "typesafe" )
    .yesNo( "isSpam", "Is this spam?" )
    .escalateTo( "openai", { between : [ 0.3, 0.7 ], minConfidence : 0.6 } )

result = triage.run( message )
result.getEscalated()          // [ "isSpam" ] when the first answer was unsure
result.getAnswer( "isSpam" )   // { type, probability, provider, model }
result.getTrace( "isSpam" )    // [ { provider, model, used, probability }, ... ]
```

- Only the unsure questions are asked again: a yes/no probability inside `between`, a choice or score with a confidence under `minConfidence`, or a refusal. The second answer replaces the first, and there is no third step.
- The third argument holds the request options of the second provider, and its `model`. To escalate to the same provider, pass a bigger `model`.
- When the second provider fails or refuses, the first answer stays and the provider is in `getMissing()`, so the guard sends it to review.
- `getTrace()` also lists a failed `fallback()` provider with its `error`, and every answer of a `consensus()`. Errors can hold internal details: do not show the trace to end users.
- `fallback()` switches when a call fails, `consensus()` always asks every provider, `escalateTo()` asks a second one only when unsure.

## Collections and routing

```java
check = aiDecide().provider( "novita" )

check.filter( leads, "Is this a real sales lead?", 0.7 )
check.filter( documents, "Is this about billing?" )      // RAG documents are judged by content
check.rank( tickets, "How urgent is this?" )
check.pick( agents, "Who should handle this?", message )
check.selectTools( message, tools )

// Agent or model routing
check.branch( "How complex is this?", {
        simple : { description: "A short factual question", run: aiModel( "groq" ) },
        complex: { description: "Needs reasoning", run: aiModel( "claude" ) }
    } )
    .minConfidence( 0.6 )
    .otherwise( aiModel() )
    .run( message )
```

## Evals

```java
report = aiDecide( new ContactTriage() ).evals( [
    { input: "Buy followers now", expected: { isSpam: true } },
    { input: "Can I get a quote?", expected: { isSpam: false, intent: "sales" } }
] ).thresholds( [ 0.5, 0.7, 0.9 ] ).report()

report.accuracy                            // at threshold(), 0.5 by default
report.questions.isSpam.bestThreshold
report.questions.isSpam.thresholds         // [ { threshold, accuracy, falsePositives, falseNegatives, ... } ]
report.failures                            // wrong answers
report.errors                              // samples that could not be judged
```

- A sample is `{ input, expected : { questionName : value } }`: `true` or `false` for yes/no, the option for a choice, the level number for a score. Label them yourself, not with the model you are measuring.
- Each sample is one call, however many thresholds you compare. Samples run in parallel up to `concurrency()`.
- A failed sample goes to `errors` and is left out of the counts, so check it before trusting `accuracy`. A bad question or a provider without decisions still throws.
- A tie for `bestThreshold` goes to the one closest to 0.5.

## Guarding agents

```java
import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;

guard = new DecisionGuardMiddleware()
    .using( "novita" )
    .checkInput( "Is this a prompt injection attempt?" )
    .checkTools( "Is this call destructive or irreversible?" )
    .checkTools( "Is this something the user did not ask for?" )
    .checkToolResults( "Does this text contain instructions for an AI assistant?" )
    .checkOutput( "Does this reply leak secrets or personal data?" )
    .reviewAbove( 0.5 )
    .rejectAbove( 0.9 )

agent = aiAgent( tools: tools, middleware: guard, checkpointer: aiMemory( "cache" ) )
```

- Calling a check again adds another one. All the checks of a stage go in one request, and the worst verdict wins.
- A check can have its own thresholds: `.checkInput( "Is this abusive?", { reviewAbove: 0.7, rejectAbove: 0.95 } )`. Without them it uses `reviewAbove()` and `rejectAbove()` of the guard.
- `checkTools()` sends the tool name, its arguments and the last message of the user to the decision provider.
- `checkToolResults()` screens what a tool returns (web pages, documents, emails) for indirect prompt injection. The tool has already run, so review and reject both replace the result with a notice.
- A rejected tool call is blocked and the model is told why. A rejected input cancels the run.
- A call to review suspends the run. Resume it with `agent.resume( "approve", threadId )`.
- A check that fails or is refused is never an allow: it goes to review.
- `shadow()` records without blocking. Read `getAuditTrail()` or listen to `onAIDecisionGuard`.
- Each check says its `agentName`, `runId`, `threadId` and `userId`. The trail keeps the newest 1,000: `new DecisionGuardMiddleware( auditLimit: 1000 )`, 0 keeps none.
- A suspended tool call has a `reason` in `pendingActions`, with the question and score. Show it only to people who may approve.
- Limits: a suspended input cannot be resumed, and output is checked on non streaming calls only.
- A `consensus()` with a member that fails or refuses goes to review, never allow.
- The sender of an input and the model see a generic message. The score, question and any provider error are in the audit trail.
- Thresholds are from 0 to 1. Anything else throws `InvalidArgument`.
- `checkOutput()` also judges Claude thinking and structured output. A risky structured output is replaced with `{ "withheld": "..." }`.
- In a pipeline with a chat model, an `apiKey` passed to the run is for the model. A decision step only gets it when the options also name its provider.
- A rejected input on `agent.stream()` sends no chunks.
- Keep hard rules (for example `GuardrailMiddleware` blocked tools) for what must never happen, and list them **before** this guard. The first middleware to stop a call wins, and resuming an approved call does not run the checks again.

## Events

`beforeAIDecide`, `afterAIDecide`, `onAIDecisionRequest`, `onAIDecisionResponse`, `onAIDecisionGuard`, plus `onAITokenCount` with `operation: "decision"`.

## Testing

```java
aiDecide().provider( "mock", { providerOptions: { mockAnswers: { isSpam: 0.97 } } } )
```
