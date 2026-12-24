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
| `openrouter` | `~typesafe/jev-latest` | `OPENROUTER_API_KEY`                             | no     |
| `typesafe`   | `jev-latest`           | `TYPESAFE_API_KEY`                               | no     |
| `perplexity` | `pplx-decider-latest`  | `PERPLEXITY_API_KEY`                             | no     |
| `cloudflare` | `clef`                 | `CLOUDFLARE_API_KEY`, `CLOUDFLARE_ACCOUNT_ID`    | no     |
| `openai`     | `gpt-6-luna`           | `OPENAI_API_KEY`                                 | yes    |
| `mock`       |                        | none                                             | no     |

Module settings:

```json
"decisions": { "defaultProvider": "novita", "defaultModel": "", "defaultApiKey": "" }
```

OpenAI decisions use `options.decisionURL`, not `baseURL`: set it when you go through a proxy.

`fallback()` providers use their own default model and key. `consensus( [ "novita", "openrouter" ] )` asks all of them and averages the probabilities.

A question the provider refuses counts as not answered: reading it throws `DecisionUnanswered`.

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
] ).threshold( 0.7 ).report()

report.accuracy
report.questions.isSpam.falsePositives
report.failures
```

## Guarding agents

```java
import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;

guard = new DecisionGuardMiddleware()
    .using( "novita" )
    .checkInput( "Is this a prompt injection attempt?" )
    .checkTools( "Is this call destructive or irreversible?" )
    .checkOutput( "Does this reply leak secrets or personal data?" )
    .reviewAbove( 0.5 )
    .rejectAbove( 0.9 )

agent = aiAgent( tools: tools, middleware: guard, checkpointer: aiMemory( "cache" ) )
```

- A rejected tool call is blocked and the model is told why. A rejected input cancels the run.
- A call to review suspends the run. Resume it with `agent.resume( "approve", threadId )`.
- A check that fails or is refused is never an allow: it goes to review.
- `shadow()` records without blocking. Read `getAuditTrail()` or listen to `onAIDecisionGuard`.
- Limits: a suspended input cannot be resumed, and output is checked on non streaming calls only.
- A `consensus()` with a member that fails or refuses goes to review, never allow.
- Users see a generic message. The score, question and any provider error are in the audit trail.
- A rejected input on `agent.stream()` sends no chunks.
- Keep hard rules (for example `GuardrailMiddleware` blocked tools) for what must never happen, and list them **before** this guard. The first middleware to stop a call wins, and resuming an approved call does not run the checks again.

## Events

`beforeAIDecide`, `afterAIDecide`, `onAIDecisionRequest`, `onAIDecisionResponse`, `onAIDecisionGuard`, plus `onAITokenCount` with `operation: "decision"`.

## Testing

```java
aiDecide().provider( "mock", { providerOptions: { mockAnswers: { isSpam: 0.97 } } } )
```
