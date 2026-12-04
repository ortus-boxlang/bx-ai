# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

* * *

## [Unreleased]

### 🐛 Fixed

- **Claude no longer fails from the second turn of a conversation with memory.** The memories store a `timestamp` on every message, and `ClaudeService` sent each message as it was, so once the first turn came back from memory the API answered `messages.0.timestamp: Extra inputs are not permitted`. Claude now gets only `role` and `content` on each message, streaming or not.

## [3.8.0] - 2026-11-26

### ⚠️ Migration

- **A gateway turn is now keyed by user and conversation.** `GatewaySession` ran every turn with only `{ threadId }`, so the agent's memory (keyed by user and conversation) was one shared bucket: every chat on every platform saw every other chat's messages. Each turn now runs with a `conversationId` and, when the platform names the sender, a `userId`. The conversation is the chat namespaced by its gateway (`telegram:42`), plus the platform thread when there is one (`telegram:42:topic-7`), so a Telegram forum topic or a Slack thread is its own conversation. `threadId` still names the run (queueing, cancel, steer, checkpoints). Conversations a gateway kept in the old shared bucket are not found under the new keys. Override the new public `resolveConversationId( message, sourceGateway )` to move a chat to another conversation, or `turnOptions( message, sourceGateway, threadId )` to name the identity another way, for example with a platform-qualified user id.

- **Jdbc memory now keeps each user and conversation in a row of its own.** The `userId` and `conversationId` you pass to `add()`, `getAll()`, `clear()`, `trim()`, `summarize()` and the other memory calls were ignored by `jdbc` memory: it held one row, so every user and conversation of an agent shared one bucket (`cache`, `file` and `session` memory already separated them). A call that names another scope now reads and writes the row for it, with `memory_key` set to `<key>::<userId>::<conversationId>` and `user_id` and `conversation_id` filled, so no table change is needed (`memory_key` stays the primary key). The row is read afresh on every call, so two processes on one database see each other's messages. A call with no ids, or with the ids the memory was built with, is answered by the memory itself, as before. Messages an agent kept in the old single row are still there under the memory's own key, and are no longer returned for a call that names a user or a conversation. `JdbcMemory.summarize()` for another scope no longer throws `JdbcMemory.UnsupportedScope`: it summarizes that scope. `window` and `summary` memory are not changed.

- **Window and summary memory now keep each user and conversation apart.** They held one list of messages, so the `userId` and `conversationId` of a call were ignored and every user of a memory shared it. `window` is the default memory, so an agent built with `aiAgent()` and run with `{ userId, conversationId }` (as a gateway does) showed Bob all of Alice's messages, and sent them to the model in his turns. Now a call that names another user or conversation reads and writes a list of its own; `hybrid` memory, whose recent messages are a window memory, follows. A call with no ids, or with the ids the memory was built with, uses the memory's own list, as before. These lists live in the process, as the messages always did: they are lost on a restart and are not shared between servers (use `cache` or `jdbc` memory for that). Messages a memory gathered under the per-call ids before this are in its own list and are no longer returned for those ids.

### 🥊 Added

- **`providerId` in `AiModel.getConfig()`.** `getConfig().provider` is the service display name (`OpenAICompatible`, `DockerModelRunner`), which `aiService()` and `aiChat()` do not accept for those two providers (`openai-compatible` and `docker`). Pass `getConfig().providerId` instead: it is the id every provider is registered under, for all of them. `provider` is unchanged. Services also have a `getProviderId()` method, and `OpenAICompatibleService` and `DockerModelRunnerService` report their id even when built without `aiService()`.

- **`maxConversations` for window and summary memory.** How many other users' and conversations' lists one memory keeps in the process, `1000` by default (`0` for no limit). Past it, the least recently used one is dropped; the memory's own list never is. `aiMemory( memory: "window", config: { maxConversations: 500 } )`.

- **`discoverySubject` for MCP OAuth.** `withOAuth( { discoverySubject : "alice" } )` (a name, or a function with no arguments) says whose tokens a call with no context uses, such as listing the tools when an agent starts. Before, such a call always used the subject `"default"`, so a server that needs a sign in to list its tools only worked for an agent whose people all shared one sign in.

- **OAuth for MCP clients**: `MCP( url ).withOAuth( { redirectUri: ... } )` signs in to an MCP server that is protected the way the MCP authorization specification describes, and keeps the access token fresh. It reads the server's Protected Resource Metadata and the authorization server's metadata, gets a client id (one you give, a Client ID Metadata Document, or Dynamic Client Registration), signs the person in with PKCE (S256) and the `resource` parameter, checks the `iss` of the callback, and sends `Authorization: Bearer` on every request, refreshing the token before it expires and once more after a `401`. See `src/docs/main-components/mcp-oauth.md`.
  - `mcpClient.startAuthorization( subject )` returns `{ authorizationUrl, state }`, `mcpClient.completeAuthorization( code, state, issuer )` finishes it at your callback route, `isAuthorized( subject )` and `revokeAuthorization( subject )` tell and forget. A call with no usable tokens fails without reaching the server and fires the new `onMCPAuthorizationRequired` event (`reason`: `no_token`, `unauthorized`, `insufficient_scope`).
  - **Per person**: the `subject` option is a name or a function `( context ) => string`. `send( tool, args, context )` has a new optional `context`; `MCPTool` passes `{ chatRequest }`, so `( context ) => context.chatRequest.getUserId()` gives each person their own tokens (and, with `withHandshake( true )`, their own MCP session) on one shared client.
  - **Token stores**: tokens, the client registration and pending sign ins live in an `IMCPTokenStore`, three methods (`get`, `set`, `remove`) so it is easy to write one that encrypts. `CacheMCPTokenStore` (default, a BoxLang cache), `FileMCPTokenStore` and `JdbcMCPTokenStore` ship; pick with `store: "cache" | "file" | "jdbc" | "my.Class" | instance` and `storeOptions`. The file and JDBC stores keep plain text.
  - `oauth: { ... }` is accepted in the config of `withMCPServer()` and in an agent's `mcpServers` entries.
  - Every address in the flow must be `https` (plain `http` only for `localhost`), and an authorization server that does not list PKCE `S256` is refused.

### 🐛 Fixed

- **MCP server on STDIO wrote its logs to stdout.** Lines like `[INFO ] [MCP] Starting STDIO transport` went to stdout between the JSON-RPC messages, which breaks a client (the MCP stdio transport allows only MCP messages there). `MCPRequestProcessor::processStdio()` now moves the runtime's console log appenders to stderr before it logs anything. File logging is unchanged.

- **MCP server answered notifications.** A message without an `id`, such as `notifications/initialized` or `notifications/cancelled`, got a `Method not found` error. A JSON-RPC notification never gets a response: `MCPServer.handleRequest()` returns an empty struct for one, STDIO writes nothing, and HTTP answers `202 Accepted` with no body.

- **`@mcpTool` tools lost their parameters.** A tool registered by `scan()`/`scanClass()` was listed with an empty `inputSchema`. It now lists the method's parameters with their type, whether they are required, and the `@paramName` doc hint as the description, as `aiTool()` tools do.

- **Window and summary memory keep their summary when they trim.** The summary message is the oldest message after a summarize, so a window memory dropped it as soon as new messages pushed it out, and the summary was no longer in the messages an agent sends to the model. `trim()` now keeps it next to the system message (it still counts toward `maxMessages`). Every memory now reads a conversation's earlier summary from that conversation's own summary message, so window and summary memory work like the others: `getCurrentSummary()` and `getHasSummary()` report the memory's own conversation, and a summary imported without its summary message is still kept. `SummaryMemory.clear()` for another user or conversation no longer resets the memory's own summary.

- **`providers.<name>` settings now apply to every provider.** `BaseService.configure()` looked up `providers[ variables.name ]`, the service's display name, so a provider whose name differs from the slug you pass to `aiService()` never got its settings: `providers[ "openai-compatible" ]` (service name `OpenAICompatible`) and `providers.docker` (`DockerModelRunner`) were ignored, and `openai-compatible` fell back to `http://localhost:8080/v1`. `aiService()` now gives the service its slug, and settings under both `providers.<slug>` and `providers.<service name>` are applied (the slug wins when both exist). The new `BaseService.getProviderSettings()` returns the merged `{ params, options }`.
  - **Options passed to `aiService()` (or in a profile) now win over `providers.<name>.options`.** The settings only fill the gaps, as the documented order says. Before, a module-wide option such as `baseURL` replaced the one passed in the call.
  - **`defaultParams` and `providers.<name>.params` now win over a provider's built-in chat defaults** for OpenAI and every provider that uses its `chat()` without seeding its own defaults first (such as `openai-compatible`). `chat()` and `chatStream()` merged the built-in `model` (`gpt-5.6-luna`) into the request before the service params, so `defaultParams.model` was never sent. Call params still win over all of them.

- **Summarizing keeps every conversation to itself on `cache`, `file`, `session` and `jdbc` memory.** One memory serves all of an agent's users through the `userId` and `conversationId` of each call, but `summarize()` still worked as if the memory held one conversation:

  - **Another conversation's summary was sent to the model.** The "Previous conversation summary" part of the prompt came from the memory's own `currentSummary`, which the last summarize had set for whichever user or conversation it was. Summarizing Bob's conversation after Alice's sent Alice's summary to the model (`cache`, `file`, `session`).
  - **A short conversation was emptied.** Summarizing a conversation with fewer messages than `keepRecent`, or with no summary model, wrote the memory's own messages (usually none) over it (`cache`, `file`, `session`; `jdbc` was fixed before).
  - **The earlier summary was lost on a new instance.** `currentSummary` lives on the object and was never stored, so after a restart, or on another server, the next summary started from nothing (all four).

  Now the earlier summary of any conversation is read from that conversation's own stored summary message (`isSummary`), and nothing is written when there is nothing to summarize. `getSummary()` and `export()` report the summary the same way. There is one `summarize()`, in `BaseMemory`, which saves through a `saveSummarized()` hook each memory implements, so `CacheMemory`, `FileMemory`, `SessionMemory` and `JdbcMemory` no longer have their own `summarize()`, and `JdbcMemory.summarizeScope()` is gone. `window` and `summary` memory keep one set of messages, and their summary, on the object for every user and conversation, so they are not changed.

- **Summarizing a short conversation no longer empties it.** `summarize()` on jdbc memory for a given user and conversation wrote the memory's own messages over that conversation's row when there was nothing to summarize (fewer messages than `keepRecent`) or no summary model to do it with, because `doSummarize()` returns without touching the messages in those cases. A conversation of a few messages became a conversation of none. The row's own messages are now what is written back unless a summary replaced them.

- **Jdbc memory keeps every message when several threads add to one conversation at once.** Two adds to a conversation that had no row yet both inserted it, and one failed with a primary key error, which a served agent returned as a failed turn. Adds, `setSystemMessage()` and `removeSystemMessage()` for another user or conversation also read the row, changed it and wrote it back without anything between them, so a second thread overwrote the first one's message: six simultaneous turns on one conversation kept 7 of 12 messages. Now those three take a lock named for the datasource, table, key, user and conversation, so every memory in the process that reaches the same row waits for the others, and an insert that loses the race to another process falls back to an update. Two processes writing to the same conversation at the same instant can still lose a message, as before.

- **A sub-agent now runs for the same user and conversation as its parent.** The delegate tool called `subAgent.run( task )` with no ids, so every sub-agent with its own memory used the empty user and conversation: with jdbc memory, one row shared by everyone who ever delegated to it. The delegate tool now reads `userId` and `conversationId` from the parent's request and passes them on. With none set, nothing changes. `AiBaseRequest` has a new `conversationId` property and `getConversationId()`, next to `userId`.

- **MCP OAuth in a web request.** The token request of a sign in was sent with an empty body when the app ran as a web server, because the form fields were held in an argument called `form`, which is a reserved scope there. It is renamed, so signing in works under CommandBox and the MiniServer, not only in a script.

## [3.7.0] - 2026-11-04

### ⚠️ Migration

- **MCP servers no longer trust forwarded headers by default.** `X-Forwarded-For`, `CF-Connecting-IP`, `True-Client-IP` and `X-Real-IP` used to be read from anyone, so any client could choose its own IP. Now the client IP is the address of the connection unless you list your proxies with `server.withTrustedProxies( [ "10.0.0.0/8" ] )` or the `mcp.server.trustedProxies` setting. `[ "*" ]` restores the old behavior. This changes `getClientIP()`, the IP allowlist (`withAllowedIPs()`) and the `ip` rate limit: a server behind a proxy that uses the allowlist must now set its trusted proxies.

### 🐛 Fixed

- **OpenAI image default model**: `gpt-image-1` was shut down by OpenAI on 2026-10-23, so `aiImage()` with the OpenAI provider failed with `The model 'gpt-image-1' does not exist`. The default is now `gpt-image-2.5-flare`. Pass `model: "gpt-image-2.5-sunburst"` for OpenAI's most capable image model.

- **BoxLang cache timeouts are in seconds**, but several stores passed minutes, so entries expired 60 times too early: the HITL `CacheDecisionStore` (a grant that should last 10 minutes lived 10 seconds) and `CacheMemory.saveState()` checkpoints (`ttl` is minutes, the cache got the minutes as seconds). Both now convert to seconds.

- **IP normalization of MCP servers** counted the characters instead of the colons of an address, so a port was never removed from `192.168.1.1:8080` and the IPv6 address `::1` became `1`. Bracketed IPv6 (`[::1]:8080`) is now handled too.

- **`SchemaBuilder::fromObject()` given a class path string** (`SchemaBuilder::fromObject( "models.Person" )`) failed with `The requested key [new] was not located`. It created the class with `new #path#()`, which BoxLang reads as a variable named `new` until 1.19; it now uses `new "#path#"()`, which works on every version.

- **Mistral speech** no longer sends a `voice` field. Mistral only knows `voice_id` and answered "voice is not supported for speech v1" (HTTP 400, code 3051) when a voice name (or the voice of another provider, such as OpenAI's `nova`) reached it. The public `voice` setting is translated: a UUID is sent as `voice_id`, the name of one of the account's voices is looked up in the account's voices (exact, case-insensitive, cached) and its id is sent, and a name with no match is dropped so the first preset voice is used. The default model is now Voxtral TTS 3, `voxtral-mini-tts-3-0` (`voxtral-mini-tts-2603` is deprecated and retires on 2027-04-30). Voice lookups use `GET /v2/audio/voices`, the v1 list is deprecated.

### 🥊 Added

- **MCP server rate limiting**: limit how often one client can call an MCP server you build with `mcpServer()`. `server.withRateLimit( 100 )` or `withRateLimit( { limit: 100, window: 60, key: "ip", store: "cache", cacheName: "mcpLimits", failOpen: true } )`, `withRateLimit( false )` to turn it off. It is a sliding window counter, checked before authentication, so floods of failed logins are limited too. A CORS preflight is not counted.
  - `key` is `"ip"` (default), `"apiKey"` (only a key the API key provider accepts is its own bucket, unknown keys are counted on the IP first, so a flood of fake keys is refused before the API key provider runs), `"global"`, or a lambda `( requestData ) => string` (an empty result means no limit for that request). Keys are hashed before they are stored.
  - Blocked requests get `429`, JSON-RPC error `-32002` and `Retry-After`, `X-RateLimit-Limit`, `X-RateLimit-Remaining` and `X-RateLimit-Reset` (the `X-RateLimit-*` headers are also sent on allowed requests). A store failure lets the request through (`failOpen: true`) or answers `503`.
  - Counters live in a BoxLang cache by default (`cacheName`, use a dedicated one), for exactly their window (cache timeouts are seconds), or in `"memory"`, or in your own class that implements `IRateLimitStore` (`increment`, `get`, `remove`).
  - Nothing is logged on the request path: blocked requests, store errors and history failures only change the stats, so a flood cannot fill the logs. `onMCPRateLimitHit` (new event) fires at most 10 times a minute per server. `getStats()` has `security.rateLimitFailures` and a `rateLimit` section (allowed, blocked, store errors, top 20 blocked clients) with exact totals.
  - Settings `mcp.server.rateLimit` (`enabled` false by default, `limit` 60, `window` 60, `key`, `store`, `cacheName`, `failOpen`) set the defaults for every MCP server.

- **MCP rate limit: several limits, on/off, reset, history and reports**
  - Several limits on one server: `withRateLimit( { limits: [ { limit: 60, window: 60 }, { limit: 1000, window: 3600 } ] } )`. A request has to pass all of them, a refusal does not use up the other limits, and `Retry-After` is the longest wait. `limit` and `window` still work for a single limit.
  - `server.disableRateLimit()` and `server.enableRateLimit()` switch the checking without losing the setup, counters or history. `isRateLimitEnabled()` tells which. `withRateLimit( false )` still removes the limit. `getStats().rateLimit.enabled` shows the state.
  - `server.resetRateLimit()` deletes the counters of every client when the store can (`IClearableRateLimitStore`, implemented by the cache and memory stores), `server.resetRateLimitStats()` clears the stats and the history.
  - History per client and per UTC day (requests, blocked, busiest minute, last block), kept in the BoxLang cache for `retention` days (module setting `mcp.server.rateLimit.retentionDays`, default 7, 0 for none, at most 365) so it survives a restart and is shared by the nodes that share the cache. The server writes it about every `historyFlushSeconds` (default 30, at least 5) and keeps at most `historyMaxClients` clients per day (default 500, from 50 to 5000), folding the smallest into `(other)` so totals stay exact.
  - `server.getRateLimitReport( { days: 7, top: 20 } )` returns the days and the top consumers with requests, blocked, `peakPerMinute` and `pctOfLimit`. `getStats().rateLimit` has `limits`, `retentionDays` and the top blocked clients of today, so the in-memory top list no longer grows forever.

- **Trusted proxies for MCP servers**: `server.withTrustedProxies( [ "10.0.0.0/8" ] )` and the `mcp.server.trustedProxies` setting. Empty (the default) never trusts forwarded headers. When set, `X-Forwarded-For` and similar headers are only honored when the connection comes from a trusted proxy, and the chain is read from the right. It applies to the IP allowlist and the `ip` rate limit. `[ "*" ]` trusts the headers from anyone (see Migration).

- **Manual releases**: the `Release` workflow can be run by hand (Actions, Run workflow) from `development` or `main`, with a `snapshot` input. It never runs the tests. Unchecked it makes a release (changelog, tag, publish, GitHub release, version bump), checked it makes a `-snapshot` build, whatever the branch, with no tag, release or version bump.

- The live MiniMax tests are manual now: they only run with `AI_TESTS_MINIMAX=true`.

- **Configuration profiles**: name a combination of provider, model, params, options and API key once, then select it by name. A profile is set in the new `profiles` setting, for example `fast : { provider: "openai", model: "gpt-4.1-mini", params: { temperature: 0 }, apiKeyEnv: "OPENAI_API_KEY" }`. A profile may set `description` (text for UIs, returned by `aiProfile()` and `aiProfiles()`), `provider`, `model` (shorthand for `params.model`), `params`, `options`, `apiKeyEnv` (the NAME of the env var that holds the key, preferred) or `apiKey`. Params layer as `defaultParams`, then `providers.<name>.params`, then the profile, then the params of the call. The profile `default` always exists: it is the top level `provider`, `apiKey` and `defaultParams`, and the new `defaultProfile` setting makes another profile the default. Without profiles nothing changes.
  - `aiChat( ..., options: { profile: "fast" } )`, `aiChatStream()`, `aiEmbed()`, `aiService( profile: "fast" )`, `aiModel( profile: "fast" )` and `aiAgent( profile: "fast" )`. An explicit provider, API key, param or option always wins over the profile. A profile API key is only used with the provider of the profile.
  - Agents: `agent.withProfile( "planner" )` switches the agent for good, `agent.run( input, params, { profile: "planner" } )` (and `stream()`) switches for one run only. The model is replaced, memory, tools, sub-agents, params and options stay, and so do the middleware, skills and MCP servers of the model. `agent.getProfile()` returns the active profile, and `setModel()` sets it to the profile of the new model (empty when it has none). Seed a sub-agent with its own profile through `aiAgent( profile: )`.
  - Introspection for chat UIs and remote control: `aiProfiles()`, `aiProfile( name )` and `aiProviders()` return plain structs (with `name`, `description`, `provider`, `model`, ...) and never an API key, only `hasApiKey` and the env var name. Params and options that look like secrets are masked.
  - Validation when the module starts: a profile name cannot be a provider name, `default`, or contain characters other than letters, numbers, `_` and `-`, and `defaultProfile` must name a profile. Errors are `InvalidConfiguration`. An unknown profile at call time throws `ProfileNotFound`.
  - New interception point `onAIProfileSwitch` with `{ agent, from, to, scope }`, where scope is `agent` or `run`.
  - Profiles are never copied into request options, so a key can not reach logs or events through them.
  - The params (including the model) and options of a profile only reach its own provider: `aiChat( ..., { profile: "fast", provider: "claude" } )` sends none of them to Claude.

- **Embeddings defaults**: the new `embeddings` setting (`defaultProvider`, `defaultModel`, `defaultApiKey`) gives `aiEmbed()` its own default instead of the chat provider. The order is the call, `options.profile`, the `embeddings` settings, then `defaultProfile` (provider, key and options only, its chat params are not sent to an embeddings endpoint) and the default provider. When the embeddings provider is the global provider, the global `apiKey` still applies. Empty values keep the old behavior.

- `MockService` records the other params of each request (`temperature`, `max_tokens`, ...) in `getRecorded()` as `params`.

## [3.6.0] - 2026-10-20

### ⚠️ Migration

- `MCPClient` was renamed to `MCPHttpClient` (`models/mcp/MCPHttpClient.bx`). Code that uses the `MCP()` BIF is not affected (the named argument `MCP( baseURL: url )` still works, the new name is `mcpServer`). Code that created the class directly with `new bxModules.bxai.models.mcp.MCPClient( url )` must use `MCP( url )`. `MCP()` now returns an `IMCPClient`, either an `MCPHttpClient` or an `MCPStdioClient`.

### 🥊 Added

- **MCP client over stdio**: `MCP( { command: [ "bxplaywright", "mcp" ], env: {}, cwd: "", inheritEnv: true, maxRestarts: 2, commandGuard: fn, timeout: 30000 } )` launches an MCP server as a child process and talks to it over stdin and stdout, as the stdio transport of the MCP specification asks. It has the same methods as the HTTP client (`listTools`, `send`, `listResources`, `readResource`, `listPrompts`, `getPrompt`, `getCapabilities`, stats, callbacks) and returns the same `MCPResponse`, so `MCPTool` and agents need no change. The process is started on the first call and the `initialize` handshake with version negotiation (`2025-06-18`, `2025-03-26`, `2024-11-05`) is done for you. One background thread reads stdout and hands each answer to the caller waiting for its JSON-RPC id, so threads can share a client. Every request has a timeout and a timed out request is cancelled with `notifications/cancelled`. stderr is written to the `ai` log and its last lines are kept (`getStderrTail()`), lines on stdout that are not JSON-RPC are skipped. A dead server is started again on the next call, up to `maxRestarts` times in a row, and a call that was in flight is never repeated. Several threads that make their first calls together wait for the handshake. A first start that is slower than `timeout` (for example a first `npx -y` download) does not use up the restarts. `close()` closes stdin, waits, terminates, then kills the process and the processes it started, never waits for a write that is stuck on a server that does not read, and live clients are also closed when the module unloads and when the JVM shuts down. New client events data: `transport` (`stdio` or `http`) and `baseURL` as `stdio:<executable>`. See `src/docs/main-components/mcp-stdio-client.md`.

- **MCP stdio security**: no shell is ever used, the command is an array. The module setting `mcp.stdio.allowedCommands` limits the executables (empty, the default, allows any): a command without a directory (`npx`, `npx.cmd`) is matched by name, a command with a directory must be listed with that exact path, and a setting that is missing, null or not an array refuses the command (only an explicit empty array allows all). Paths are compared with their exact case. `close()` also ends the processes a launcher left running when it exited on its own. `commandGuard` receives the command when the client is built and before every launch. Options a stdio server does not have (the HTTP-only ones, `prefix` and `toolFilter`, or a typo such as `commandGaurd`) throw `InvalidArgument` instead of being ignored. A refused command throws `MCPCommandRefused`, also from `withMCPServer`. On Windows `npx` is resolved through `PATHEXT` and `.cmd` files are started with `cmd.exe /c`.

- **Stdio servers in agents and models**: `withMCPServer( { command: [ ... ] }, { prefix, toolFilter, timeout } )` and `withMCPServers( [ url, { url }, { command, prefix }, client ] )` accept stdio servers, as does the `mcpServers` argument of `aiAgent()` and `aiModel()`. New `closeMCPServers()` on agents and models closes the clients they built themselves. The options that only exist for HTTP (`token`, `headers`, `user`, `password`, `urlGuard`, `redirects`, `maxResponseBytes`, `httpVersion`, `handshake`) throw `InvalidArgument` for a stdio server.

- **`IMCPClient` and `BaseMCPClient`**: the MCP clients now share an interface and a base class that owns the timeout, callbacks, stats, events and the JSON-RPC request of each operation. `MCPHttpClient` and `MCPStdioClient` only implement the transport.

- **MCP example** `examples/mcp/10-mcp-stdio-client.bxs`.

- **MCP client** `withHttpVersion( "HTTP/1.1" )` (and the `httpVersion` option of `withMCPServer`): the default stays `HTTP/2`, which on a plain http address starts with an upgrade request (h2c) that some servers answer badly when the body arrives after the headers. HTTP/1.1 sends no upgrade.

- **MCP client** `listTools( cursor )` takes the `nextCursor` of a previous answer, so the tools of a server that pages them can be read page by page.

- **MCP client controls** for callers that must limit what a client may reach, all opt in and unchanged by default: `withUrlGuard( fn )` is called with the URL before every request and refuses it when it returns `false` or throws, so nothing is sent; `withRedirects( false )` turns a redirect into a failed response; `withMaxResponseBytes( n )` refuses a response longer than `n` characters (the body is read first, so it limits what is parsed and returned, not what is downloaded); `withHandshake()` sends `initialize` and `notifications/initialized` once and sends back the `Mcp-Session-Id`. `withMCPServer( server, config )` accepts the same options as `urlGuard`, `redirects`, `maxResponseBytes` and `handshake`, plus `prefix` (tools are exposed as `prefix__name` so two servers cannot clash, the server still receives the original name) and `toolFilter` (an array of tool names, only these are exposed).

- **MariaDB vector memory** (`MariaDBVectorMemory`, `aiMemory( memory: "mariadb" )`): vector storage and semantic search on MariaDB 11.7+ using the native `VECTOR(n)` type, an HNSW `VECTOR INDEX` and the `VEC_DISTANCE_COSINE` / `VEC_DISTANCE_EUCLIDEAN` functions, so ranking runs in the database. Supports `COSINE` and `L2` (MariaDB has no native dot product), `autoCreate`, the HNSW `m` option, and `userId` / `conversationId` isolation. MariaDB allows one vector index per table, so collections sharing a table share its metric and dimensions. Works as a `HybridMemory` `vectorProvider`. Requires the `bx-mariadb` module.

- **HTTP streaming speech demo** (`examples/http-streaming-speech`): a runnable MiniServer demo that streams `aiSpeakStream()` audio to a browser, either as raw mp3 for an `<audio>` tag or as PCM events with word timestamps for a Web Audio player with barge-in.

- **Cartesia provider** (`cartesia`): text-to-speech with Sonic (mp3, wav, pcm, mulaw, alaw) and speech-to-text with Ink-Whisper. Use `aiService( "cartesia", apiKey )` or set `CARTESIA_API_KEY`. `translate()` throws `UnsupportedCapability`. `flac` and `opus` throw `InvalidArgument`.

- **Streaming text-to-speech**: new `aiSpeakStream( text, callback, params, options )` BIF and fluent `aiSpeak().text( "..." ).stream( callback )`, backed by the new `IAiSpeechStreamService` interface and the `speechStream` capability. The callback receives `{ type: "audio", data, format, sampleRate, sequence }`, `{ type: "timestamps", ... }` and a final `{ type: "done", chunks, bytes }`, so audio can be restreamed to a client as it is generated. Return `false` from the callback to stop early. Supported by Cartesia (bytes for mp3 and wav, SSE with word timestamps for pcm, mulaw and alaw), ElevenLabs, OpenAI, Mistral and Gemini. Grok only streams over a WebSocket, which is not implemented.

### 🐛 Fixed

- **CI cost**: pull requests no longer give the tests the API keys of the providers that charge per call (OpenAI, Claude, Grok, Mistral, DeepSeek, Perplexity, MiniMax, Cohere, HuggingFace, ElevenLabs, Cartesia). Ollama, the vector stores and the free tier providers still run. Add the `run-inference-tests` label to a pull request to run the paid ones, they always run on `development` and releases. A test that fails only because its key is missing is skipped in a run without them (`AI_TESTS_PAID_PROVIDERS=false`).

- **MCP stdio server** (`MCPRequestProcessor::processStdio()`) never ended: when stdin closed, the failed read was answered with an error and tried again in a loop that wrote `-32600` errors to stdout forever. A closed stdin now stops the transport, which is how a client asks a stdio server to stop.

- **Example `09-mcp-stdio.bxs`** printed its start banner to stdout, which is the protocol stream. It now goes to stderr.

- **MCP client** `withTimeout( ms )` is documented in milliseconds but the value was passed to `bx:http`, whose timeout is in seconds, so `withTimeout( 10000 )` waited about 2.8 hours. It is now converted to seconds (rounded up, at least 1).

- **MCP client** read the first `data:` line of an event stream as the answer, so a server that sent a notification before the answer (progress, log) made the call return the notification. Messages that are not a JSON-RPC response are now skipped.

- **MysqlVectorMemory** placed metadata filter keys directly into SQL. Filter keys are now validated (letters, numbers and underscores) and an invalid key throws `MysqlVectorMemory.InvalidFilterKey`.

- **ElevenLabs** ignored the requested voice, model, output format and speed, so `voice`, `.female()` and `outputFormat` had no effect. They are now honored, `wav` output is a real wav, and the STT upload uses the documented `file` field. The default voice is now the premade Sarah voice because Rachel is a library voice that free plan keys cannot use over the API.

- **Grok** text-to-speech now sends the documented xAI body (`text`, `voice_id`, `language`, `output_format`) and the default voice is `eve`. The `male()` and `female()` keywords map to `rex` and `eve`.

- **Mistral** text-to-speech now decodes the JSON `audio_data` response, and a UUID voice is sent as `voice_id`.

- **Gemini** text-to-speech returned headerless PCM labelled as wav. It is now wrapped in a RIFF header so the file plays.

- **Cloudflare Workers AI provider** (`cloudflare`): chat, streaming, tool calling and embeddings through the Workers AI OpenAI compatible endpoints. Requires an account ID via the `accountId` option or the `CLOUDFLARE_ACCOUNT_ID` environment variable, plus `CLOUDFLARE_API_KEY`. Defaults to `@cf/openai/gpt-oss-20b` for chat and `@cf/baai/bge-base-en-v1.5` for embeddings.

- **Mistral** text-to-speech failed with `Voice 'Charlotte' not found` because `Charlotte` is not a valid Mistral voice, and OpenAI's default voice (`ash`) also leaked into Mistral requests. With no voice requested, Mistral now uses the first preset voice from `GET /v1/audio/voices` (looked up once and cached). If that lookup fails the request is still sent and Mistral's own error is shown. The `male()` and `female()` shortcuts for Mistral now use that provider default.

- **Gemini** text-to-speech defaulted to `gemini-2.5-flash-preview-tts`, which is no longer listed in the Gemini docs, and failed with an empty error message. The default is now `gemini-3.8-flash-tts`, and errors include the HTTP status, the model and the response body.

- **Gemini** streaming text-to-speech failed with `Unable to parse stream event: Failed to parse JSON [DONE]`. The Interactions stream ends with a non-JSON `[DONE]` sentinel. Speech streaming now ignores it, for every provider that uses SSE.

## [3.5.0] - 2026-09-11

### ⚠️ Migration

- **Minimum BoxLang runtime is now 1.14.0** (`box.json` `minimumVersion`, previously 1.8.0). BoxLang ≤1.13 resolves unqualified identifiers inside a `catch` body against the class `variables` scope before locals and `arguments`; 1.14.0 fixed this. The module still qualifies its own catch reads, but middleware, tools, and interceptors authored against this module should not rely on older runtimes. The build now compiles and tests against 1.17.0.

### 🥊 Added

- **Transport-agnostic gateway processing API**: `GatewayRequestProcessor` now exposes `processInbound()`, `processHandshake()`, `readInteraction()`, and `submitDecision()` as statics that touch no transport at all — they take the pieces of a request (gateway name, raw body, headers, query params) and return a normalized `{ statusCode, body, contentType, headers }` result. A host framework that already has a router (ColdBox's `route( "/gateways" ).toAiGateway()` terminator) mounts the gateway surface wherever it likes instead of being tied to `cgi.PATH_INFO` and `public/gateway.bxm`. `processHttp()` is now a thin layer over the same statics, so the existing `/~bxai/gateway.bxm` surface is unchanged.
- **`processInbound()` dispatches, not just parses**: pass a `GatewaySession` and every parsed message is handed to `handleInbound()` and acked `202` immediately — the returned BoxFutures are deliberately never joined, since a platform webhook times out in seconds while an agent turn does not. The response reports which thread each message landed on (`{ accepted, messages: [ { id, threadId } ] }`, plus an `X-Thread-Id` header for single-message events) so a caller can correlate the reply that arrives later. Called without a session it parses only and returns `200` with the normalized messages, exactly as before.
- **`IGateway.verifyHandshake()` + the `"verifyHandshake"` capability**: answers the GET a platform sends to verify a webhook URL before it starts POSTing to it (Meta's WhatsApp Cloud `hub.challenge` echo being the canonical example). Defaults to `GatewayCapabilityNotSupported`, so only gateways whose platform performs one override it; `MockGateway` is the reference implementation, and `processHandshake()` answers `405` for any gateway that does not declare it.
- **`GatewaySession.resolveThreadId()` is now public**: pure and side-effect free, it was already the only way to know which thread a message resolves to. A caller that dispatches without waiting on the turn needs it to report where the work landed, and `getQueueDepth()`/`cancelRun()` are addressed by a thread id the caller has to be able to compute in the first place.

- **Cohere streaming tool loop**: `CohereService.chatStream()` forwarded only `parsedChunk.text` and hardcoded `toolCalls: []`, so tools bound to a streamed Cohere call were sent to the model and then silently ignored — the stream ended on the tool plan and no tool ever ran. The stream now accumulates Cohere v1's tool events (`tool-calls-chunk`'s per-index `tool_call_delta`, whose `parameters` arrive as partial JSON, plus the authoritative `tool-calls-generation`, falling back to `stream-end.response.tool_calls`) into the same normalized tool calls the blocking path produces, then runs the full tool loop: `beforeToolCall`/`wrapToolCall`/`afterToolCall`, the same "decide, then execute" split so nothing runs while any call could still suspend, `afterToolBatch`/`defer` participation with a combined suspension carrying `assistantMessage` + `resumeLedger`, and a `tool_results` follow-up turn that honours `interactionCount`. `chatStream()` reads `_resumeContext` like `chat()` does and finishes a suspended batch through a new `resumeToolBatchStream()` — no LLM replay, nothing already executed runs twice. The tool plan is normalized onto `delta.reasoning` (never merged into `content`), and the SSE transport now goes through `wrapLLMCall` (context carries `stream: true` and an `emitSSEChunk` feeder) so record/replay middleware is no longer blind to Cohere streaming. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

### 🐛 Fixed

- An inbound event whose body is not valid JSON is now rejected with `400` and a message naming the parse failure, instead of surfacing as a generic `500`.
- OpenAI-compatible chat providers now fail with a `ProviderError` when a response omits `choices` and use top-level `message` when present, preventing intermittent Mistral tool-call crashes from `KeyNotFoundException`.

- **Cohere follow-up rounds now surface provider errors**: A tool-results follow-up turn that came back in Cohere's error shape (`{ message }` with no `text`) was handed back as the assistant's answer, or streamed to the consumer as content. Every round now applies the same `ProviderError` check the first turn does. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere streaming afterLLMCall fires before a truncated tool call throws**: A stream whose tool arguments were truncated (or whose tool call arrived without a name) threw `CohereStreamError` before `afterLLMCall` ran, so audit/logging middleware lost the billed call entirely. The error is now raised after the hook. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere streaming always terminates the stream**: A tool exchange whose follow-up answer was empty emitted no chunk at all, leaving a consumer waiting on a `finish_reason` forever. Both the streamed tool loop and the resumed batch now emit the same empty-content `finish_reason: "stop"` terminator. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere streaming wrapLLMCall parity**: The streamed request body is now serialized inside the `wrapLLMCall` inner function, so a middleware that replaces or edits `context.dataPacket` reaches the wire; the accumulators reset per attempt, so a retrying middleware no longer doubles the streamed content, usage and tool calls; and a middleware that returns a canned struct for a streaming call without feeding `context.emitSSEChunk` now fails with a `CohereStreamError` naming the contract instead of silently producing no chunks. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere beforeLLMCall fires on every LLM round**: Only the first turn of a tool exchange fired `beforeLLMCall`, so a budget or guard middleware could not stop (or rewrite the packet of) any follow-up round. Each round now fires the hook, honours a terminal result, and re-reads a replaced `context.dataPacket`. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere onAITokenCount per follow-up round**: Only the first round of a Cohere tool exchange announced `onAITokenCount`, under-counting every cost and audit listener for multi-round runs. Each round now announces its own billed usage. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere tool schemas without `required` or descriptions no longer throw**: Building a Cohere request from a tool whose schema omitted `required`, `description` or a parameter `type` (routine for MCP tools and hand-rolled `setSchema()` calls) failed while building the packet. The conversion now defaults them, matching `BedrockService.formatToolsForCohere()`. Pre-existing, surfaced by the streaming tool loop. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Cohere stream chunk-parse log qualified**: The error log for a malformed SSE frame read an unqualified `chunk.data` inside a `catch` body, which resolves against the class `variables` scope on BoxLang 1.13 and earlier. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **FlightRecorderMiddleware is stream-aware**: Cohere and Bedrock route their SSE transports through `wrapLLMCall`, where the recorder happily taped a streaming call's transport return value as if it were a response body and, on replay, handed that back instead of emitting frames — a stream the caller never receives. Record mode now tapes a `{ stream: true }` marker and passes through; replay mode throws `FlightRecorderStreamingReplayUnsupported` naming the limitation. ([#281](https://github.com/ortus-boxlang/bx-ai/pull/281))

- **Case-only tool-argument edits are honoured**: `BaseService::resolveToolArgs()` compared the pre-hook argument snapshot with the middleware's candidate using `==`, which is case-insensitive for strings, so an edit whose only change was letter case ("paris" → "Paris", a case-corrected enum or ID) read as "no edit" and the tool ran with the original arguments. The comparison is now `compare()`-based, and the snapshot is serialized once per resolution instead of twice. ([#280](https://github.com/ortus-boxlang/bx-ai/pull/280))

- **Empty OpenAI tool arguments no longer break the turn**: OpenAI-compatible providers send `function.arguments` as `""` for a zero-argument tool call, and `jsonDeserialize( "" )` throws — killing the chat, the stream and the resume paths on a perfectly valid call. `OpenAIService` now routes every tool-argument read through a guarded `toolCallArgs()` helper (empty → `{}`, unparseable → `{}` plus a warning log), the same shape `BedrockService` already used. ([#280](https://github.com/ortus-boxlang/bx-ai/pull/280))

- **An "edit" resume decision with no edited data keeps the ledger's arguments**: `AiAgent`'s decision translation wrote `editedArgs = {}` when an "edit" decision carried no `editedData`, and the provider resume paths then invoked the tool with no arguments at all — every value silently replaced by its schema default. The slot is now written only when a non-empty struct was actually supplied, and the provider read sites guard it with `isStruct()` rather than `!isNull()`. ([#280](https://github.com/ortus-boxlang/bx-ai/pull/280))

- **_chatRequest injection follows the callable, not the schema override**: `ClosureTool.doInvoke()` decided whether to inject `_chatRequest` from `methodParameters` — a hand-set schema override used by the MCP/remote-tool path — so an override that did not list the (internal, never-advertised) `_chatRequest` parameter suppressed injection for a closure that explicitly declared it. Injection is now driven by the callable's real declared parameters. Behaviour change: `_chatRequest` was previously handed to EVERY callable, and is now passed only to callables that declare it. ([#280](https://github.com/ortus-boxlang/bx-ai/pull/280))

- **Claude streaming logs an unparseable accumulated tool input**: the `input_json_delta` accumulator swallowed a JSON parse failure in an empty `catch`, so a truncated tool-input stream ran the tool with stale arguments and left no trace anywhere. It now logs a warning naming the tool. Also removed a write-only `streamState.toolCallIndexMap` and two dead `capturedToolCall` locals. ([#280](https://github.com/ortus-boxlang/bx-ai/pull/280))

- **Seven providers dropped the tool-call interaction count when streaming**: `PerplexityService`, `HuggingFaceService`, `GrokService`, `GroqService`, `MiniMaxService`, `MistralService` and `OpenRouterService` override `chatStream()` to seed defaults and delegated to `super.chatStream()` without passing `interactionCount`, resetting the max-interaction guard to 0 on every streamed tool round trip (an unbounded tool loop). They now pass it through as DeepSeek and Ollama already did. Pre-existing, not introduced by this stack. ([#279](https://github.com/ortus-boxlang/bx-ai/pull/280))

- Tool-argument edits made by middleware are resolved once, in `BaseService::resolveToolArgs`, and honoured everywhere — including `OpenAIService`, which never consulted `ctx.toolArgs` at all and re-parsed `function.arguments` in pass 2, so a middleware that *reassigned* `ctx.toolArgs` was silently ignored there. Three further fixes to what was a per-provider copy in `ClaudeService` and `CohereService`: a HumanInTheLoop "edit" decision was silently discarded whenever an earlier middleware had also rewritten `ctx.toolArgs` (HITL now writes both the normalized and the native slot); change detection used `duplicate().equals()`, which is false for any struct holding a JSON `null`, so such tool calls always looked "edited"; and a middleware that set `ctx.toolArgs` to a non-struct wiped every argument instead of falling back to the native ones. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- Suspend/resume across `ClaudeService`, `CohereService` and `OpenAIService`: the resume ledger now carries each entry's beforeToolCall-resolved `toolArgs`, so a batch that suspended for a human decision executes the same (middleware-rewritten) arguments the non-suspended path would have; previously the resume path re-derived them from the raw tool call and silently dropped every middleware rewrite. Old checkpoints without the field still resume. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **Cohere folds only the trailing tool exchange**: `transformRequestForCohere()` collected `tool_results` from *every* completed exchange in the conversation, so on turn 3 the model received turns 1 and 2's results again as fresh tool output; earlier exchanges are now plain history. Synthetic tool-call ids (`cohere_tool_N`, for a shape that carries no ids) restarted at 1 on every turn and therefore collided across turns, matching a result to the wrong call — they now carry a per-batch discriminator. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **Truncated Cohere streaming tool arguments no longer run the tool with defaults**: `finalizeToolCallBuffers()` deserialized the accumulated per-index `tool_call_delta.parameters` buffer inside a `try`/`catch` that swallowed a parse failure and substituted `{}`. A stream cut off mid-arguments (max_tokens, a dropped connection) — delivering only `{"city":` — therefore reached the tool loop as a *valid-looking* tool call with no arguments, and the tool executed against its defaults: a silent, potentially side-effecting wrong action. A new `parseStreamToolArguments()` (mirroring `BedrockService`'s) now throws `CohereStreamError` naming the tool, the finish reason and the fact that the tool was NOT executed — raised while folding the buffers, before Pass 1 of the batch, so no `beforeToolCall` fires, no tool runs and no follow-up turn is sent. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **A Cohere streaming follow-up that asks for MORE tools no longer discards the exchange**: `sendToolResultsFollowUp()` handled a follow-up response carrying `tool_calls` by calling `chat( thisChatRequest, count + 1 )` on the *unchanged original* request — throwing away the follow-up response and re-sending the original prompt with no tool results at all, so round 1's progress was lost and any side-effecting tool from round 1 could run a second time. The follow-up now continues the same exchange: the decide-then-execute batch machinery is factored out into `executeStreamToolBatch()` (shared with `runStreamToolBatch()`, so `beforeToolCall`/`afterToolBatch`/`wrapToolCall`/`afterToolCall` and batch suspension behave identically in every round), and `sendToolResultsFollowUp()` loops — carrying the same tools/`chat_history`/preamble/params plus the accumulated `tool_results` forward, and applying the same max-interactions guard. A suspension in a later round captures the completed rounds as `assistantMessage.priorToolResults`, which `resumeToolBatch()` replays ahead of the resumed round's results. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **The same discard now fixed on Cohere's resume and blocking paths**: `resumeToolBatch()` — the path that finishes a human-approved batch — and `chat()`'s own multi-step branch both ended in `chat( chatRequest, count + 1 )` on the unchanged original request, so a follow-up that asked for one MORE tool threw away the approved batch's results, re-sent the original prompt with no `tool_results`, and could re-run every already-approved side-effecting tool. Both now share one follow-up loop with the streaming path (`runToolResultsFollowUp()`, with `sendToolResultsFollowUp()` as its text-returning wrapper): the accumulated `tool_results` plus the same tools/`chat_history`/preamble/params are carried forward, each new batch runs through `executeStreamToolBatch()` (so `beforeToolCall`/`afterToolBatch`/`wrapToolCall`/`afterToolCall` behave identically in every round), and the max-interactions guard applies per round. `executeStreamToolBatch()` now also reports the `AiMiddlewareResult` that stopped it, so a later-round cancel or suspension is RETURNED on the blocking path while the streaming path keeps emitting its `middleware_stop` sentinel. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **A resumed Cohere stream with a non-`single` `returnFormat` left the consumer hanging**: `resumeToolBatchStream()` emitted text only when the resumed batch's final response was a simple value, so `returnFormat` `all` / `raw` / `json` / `structuredOutput` produced ZERO chunks — no content and, worse, no terminator, leaving a consumer waiting on `finish_reason` forever. The final response is now rendered into the content chunk (its `text` when it carries one, otherwise its JSON serialization) and a terminating `finish_reason: "stop"` chunk is ALWAYS emitted. The value returned to the caller is unchanged. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **A streamed Cohere tool call with arguments but no name is no longer silently dropped**: `finalizeToolCallBuffers()` skipped any per-index buffer whose `name` never arrived — but the stream had already told the consumer this turn called tools (`finish_reason: "tool_calls"`), so the run continued as if no tool had ever been requested and answered from nothing. A buffer that accumulated arguments without a name now throws `CohereStreamError` naming the index, in the same shape as the truncated-arguments error and raised in the same place (while folding buffers, before Pass 1) so no tool runs and no follow-up turn is sent. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **Cohere invoked tools with the pre-middleware arguments**: both the blocking and the streamed Pass 2 called `tool.invoke( toolCall.parameters, … )` while telling `wrapToolCall` the arguments were `entry.toolArgs` — so a `beforeToolCall` middleware that rewrote `ctx.toolArgs` (a guardrail sanitizing a path, a redactor stripping a secret) saw its replacement honoured in the middleware context and ignored by the tool itself. Both paths now invoke with the resolved arguments, matching `OpenAIService`. Resolution covers both places a middleware can move them — the normalized `ctx.toolArgs` and the provider-shaped `ctx.toolCall.parameters` that `HumanInTheLoopMiddleware`'s "edit" decision replaces — by comparing each against a pre-hook snapshot. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **A Cohere tool call naming an unbound tool threw instead of telling the model**: three lookups used `tools.filter( … ).first()`, which raises on an empty array rather than returning null, so a hallucinated tool name — or a tool renamed between suspend and resume — crashed `chat()`, `resumeToolBatch()` and the streamed batch instead of feeding the model a "Tool not found" result it could recover from. All three now use `chatRequest.getTool( name )`'s `Attempt` (`isPresent()` / `get()`), matching every other provider, and log the miss. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **`AiAgent.resumeStream()` no longer silently replays the LLM on providers without streaming resume**: it passed `_resumeContext` into `stream()` unconditionally, so a provider whose `chatStream()` ignores it would just start the turn over — the human's approval discarded and the approved tools never run, presented as a successful resume. `resumeStream()` now checks `IAiService.supportsStreamingToolResume()` first and throws `AiAgent.StreamingResumeUnsupported` (naming the provider and pointing at `resume()`) instead. Support is detected structurally in `BaseService` — a provider supports it exactly when it has a `resumeToolBatchStream()` — so providers opt in by implementing that method, with no per-provider flag to keep in sync. The guard runs **before** `clearState()`, so a rejected `resumeStream()` leaves the checkpoint intact and `resume()` remains a working fallback rather than pointing at a checkpoint it just destroyed; and it applies **only to the batch path** — a single-tool-call checkpoint replays the LLM by design (`HumanInTheLoopMiddleware.beforeToolCall()` consumes `resumeDecision`), which is provider-agnostic and must keep working on Gemini and every other provider reporting `false`. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **A rejected `resume()` / `resumeStream()` no longer destroys the checkpoint**: both cleared the checkpoint first and only then called `resolvePendingActions()`, so passing the wrong number of per-call decisions threw `AiAgent.ResumeDecisionCountMismatch` **after** the only record of the suspension was gone — the run was unrecoverable and the human's approval had to be collected again from scratch. All validation that can reject the call (the decision-count check, the array-decision-on-a-single-call check and, for `resumeStream()`, the streaming-resume guard) now runs before `clearState()`, so a rejected resume leaves the checkpoint loadable and the caller can simply retry with the corrected decisions. The `StreamingResumeUnsupported` message no longer promises that `resume()` will work, only that it is the path to try. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

- **Claude invoked tools with the pre-middleware arguments**: both `chat()`'s and `chatStream()`'s Pass 2 called `tool.invoke( toolCall.input, … )` while telling `wrapToolCall` the arguments were `entry.toolArgs` — so a `beforeToolCall` middleware that rewrote `ctx.toolArgs` saw its replacement honoured in the middleware context and ignored by the tool itself. Both paths now invoke with the resolved arguments the batch entry carries, matching `OpenAIService`. ([#248](https://github.com/ortus-boxlang/bx-ai/issues/248))

## [3.4.0] - 2026-09-01

### 🥊 Added

- **Normalized reasoning (`delta.reasoning` / `message.reasoning`)**: reasoning-capable models could always be _enabled_ — `params` passes straight through to the provider body, so `params: { thinking: { type: "enabled", budget_tokens: 10000 } }` (Claude) or `params: { reasoning_effort: "high" }` (OpenAI) already reached the API. But the reasoning that came back was parsed out and **silently dropped**: Claude's stream reader only handled `text_delta`/`input_json_delta`/`tool_use`, and `BaseService` only extracted `delta.content`/`delta.tool_calls`. You paid for thinking tokens and never saw them. Reasoning now surfaces on the **same OpenAI envelope every provider already normalizes onto** — `choices[].delta.reasoning` when streaming, `choices[].message.reasoning` synchronously — so implementers read it identically regardless of which model is behind it, with no provider branching. Providers each spelling it differently on the wire (Anthropic `thinking_delta`, DeepSeek `reasoning_content`) are mapped onto that one key on **both** paths: streaming in `BaseService.sendStreamRequest()` (which OpenAI and every provider extending it already routes through) and synchronously in `BaseService.sendChatRequest()`. `MockService` replaces the transport wholesale, so it applies the identical normalization in its own overrides — otherwise tests written against the mock would be asserting a contract production doesn't have. **Every chat provider is covered**, by one of three routes: those delegating to `super.chat()`/`super.chatStream()` (Grok, Groq, Mistral, DeepSeek, OpenRouter, Perplexity, MiniMax, HuggingFace, DockerModelRunner, OpenAICompatible) and those calling the inherited transport directly (Cohere, Gemini) inherit it from `BaseService`; those building their own chunks get explicit mapping (Claude `thinking_delta`, Ollama `message.thinking`, Claude-on-Bedrock `delta.thinking` plus OpenAI-shaped Bedrock models in either spelling). **Absence is normal, never an error** — a provider or model with no reasoning simply omits the key, and `message.reasoning ?: ""` degrades silently; deliberately _not_ modeled as a capability interface, since reasoning varies per _model_ (Sonnet vs. Haiku, gpt-5 vs. gpt-4o), which a per-provider interface can't express. Reasoning is kept strictly separate from `content` and is never folded into the assistant message persisted to memory — otherwise the model's private thinking would be replayed back to it as if it had said it. `MockService` can script reasoning (`{ content: "...", reasoning: "..." }`, emitted before content just like a real provider), so reasoning-aware consumers are testable offline with no reasoning-capable model.
- **`aiGatewaySession( agent, gateways, policy )`**: wires one `AiAgent` to one-or-more `IGateway` instances for inbound message handling — a message arrives, `GatewaySession` dispatches it as an agent turn (async, off the caller's thread), and relays output back through whichever gateway it arrived on (streamed chunk-by-chunk for gateways that declare `"streaming"`, buffered into one delivery otherwise). `gateways` accepts a single gateway or an array, and each entry can be a string name (resolved via `aiGateway( name )` — core names or anything in `aiGatewayRegistry()`) or an already-constructed `IGateway` instance — mix and match. A second message arriving on a thread that already has a turn in flight is handled per a configurable `policy`: `"reject"` (immediate refusal), `"queue"` (default — buffered, dispatched once the current turn finishes), `"steer"` (spliced into the _live_ turn via `steerRun()` — not a new turn), or `"interrupt"` (`cancelRun()` the current turn, then queue the new message next). `maxQueueDepth` bounds buffered messages per thread before falling back to reject. `session.isRunning()`/`getActiveThreadIds()`/`getQueueDepth( threadId )` for lifecycle/observability queries. Fires `onGatewaySessionCreate` when constructed.
- **`AiAgent.cancelRun( threadId )` / `steerRun( threadId, message )`**: cancel or steer an agent run already in flight, addressed purely by `threadId` — no token to construct or wire up, every agent supports this out of the box. Takes effect at the run's next `beforeLLMCall`/`beforeToolCall` checkpoint: cancelling stops the run with a terminal `AiMiddlewareResult.cancel()`; steering splices a new message into the live request without restarting anything already in progress. Both return `false` as a safe no-op when the thread has no run currently in flight. Fires `onAIAgentRunCancel`/`onAIAgentRunSteer` (with `agent`/`threadId`/`reason`/`input`) whenever one actually affects a run — not on the no-op case.
- **Batch tool-call approvals into one suspension, resume without replaying the LLM call**: when a turn requests multiple tool calls needing approval, they now suspend together as ONE checkpoint instead of one at a time (the rest used to be silently skipped). `agent.resume()`/`resumeStream()` accept a single decision or an array of per-call decisions, and finish the batch directly — no LLM replay, nothing already executed runs twice. Consistent across OpenAI, Claude, Bedrock, and Cohere; streaming batching covers OpenAI and Claude (the only two with streaming tool-call support today).
- **Bedrock provider parity**: bearer-token auth (explicit `bearerToken` or `AWS_BEARER_TOKEN_BEDROCK`, opt-in only and never inferred from `apiKey`), the AWS default credential chain (explicit → env → ECS/EKS container → EC2 IMDSv2, with expiry-aware caching and a negative cache), Guardrails plus `x-amzn-bedrock-*` header passthrough, a `baseURL` endpoint override honoured by both the request URL and the SigV4 `Host` header, and Cohere / Titan-v2 embedding request shapes. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- New Gateway SPI (`IGateway`, `AgentSuspension`, `GatewayRegistry`, `aiGateway()`) with a `MockGateway` reference implementation — foundation for HTTP/CLI and future platform gateway modules.
- HITL extracted into a `models/hitl/` package: pluggable `IApprovalPolicy` implementations, a `HumanInteractionCoordinator` owning the suspend/resolve lifecycle, and gateway-attached `HumanInTheLoopMiddleware`.
- CLI gateway extracted as the reference `IGateway` implementation; `HumanInTheLoopMiddleware` now always presents through an attached gateway (zero behavior change for existing usage).
- `aiGateway()` now resolves external gateways via `aiGatewayRegistry()` instead of an interception point.
- Generic HTTP/webhook gateway (`HttpGateway`) with HMAC request signing, nonce dedup, TTL-bounded interactions, and atomic decision claims.
- Durable/session approval grants (`approve_always`/`approve_session`) via a pluggable `IDecisionStore` — cache, JDBC, and file-backed implementations, resolved through `aiDecisionStore()`.
- `CliGateway`'s approval prompt now offers `approve_always`/`approve_session`, not just approve/reject/quit.
- `HumanInTheLoopMiddleware` now defaults its `IDecisionStore` from `settings.hitl.decisionStore` instead of never having one.
- **`aiGateway( ..., register, module )`**: opt into auto-registering the constructed gateway into `aiGatewayRegistry()` — `aiGateway( "http", register: true )`, matching `aiAgent()`'s/`aiTool()`'s own auto-register pattern. Defaults to `false`. Renamed the registry accessor BIF from `gatewayRegistry()` to `aiGatewayRegistry()` to match the `aiAgentRegistry()`/`aiToolRegistry()` naming convention (breaking rename — no alias kept).
- **`IGateway.isRunning()` / `onError()`**: two new additive lifecycle hooks, alongside `onMessage()`. `isRunning()` reports whether `start()` has been called and `stop()` hasn't since. `onError()` registers a callback invoked when a gateway's connection drops unexpectedly, so a caller doesn't have to poll `isRunning()` to notice. Both default to safe no-ops; `MockGateway` is now a full reference implementation of both (plus a `simulateError()` test helper), and none of the existing core gateways need to change.
- **Gateway observability events**: `onGatewayConnect`/`onGatewayDisconnect` fire on a real `start()`/`stop()` state transition (never on a redundant call while already in that state) — `BaseGateway.start()`/`stop()` are now template methods handling this and `isRunning()` automatically for every gateway, so a concrete gateway overrides `onStart()`/`onStop()` for its own connect/disconnect logic instead of `start()`/`stop()` directly, and gets the tracking/events for free. `onGatewayMessageReceived`/`onGatewayMessageSent` fire from `parseInbound()`/`deliver()` (implemented in `MockGateway` and `HttpGateway`, the two gateways with real inbound/outbound logic today) with payload including `threadId`/`userId`/`conversationId` — so "who sent this, on which thread" is always available to an observability consumer, independent of whether `GatewaySession` is in the picture.
- `OutputGuardMiddleware` — redacts secrets/PII (email, SSN, credit card w/ Luhn check, API keys, JWTs, etc.) and strips data-exfiltration markdown from model responses. Fully offline.
- `LLMGuardMiddleware` — LLM-as-judge classification of requests/responses for prompt-injection or harmful content, using a second (cheaper/local) model.
- Untrusted-content fencing (`aiFence()`, `AiMessage.addUntrusted()`) — RAG/tool/web content is wrapped in tamper-resistant boundary markers; `${context}` is auto-fenced by default.
- Security & Guardrails Phase 1: `PromptSecurity` heuristic injection scanning, `InputSanitizerMiddleware`, global `settings.security` auto-attach, and a new `mock` AI provider for deterministic offline testing.
- `beforeLLMCall`/`afterLLMCall` now fire on the streaming path for every provider, not just OpenAI-family.
- `SummaryMemory` supports a token-based trigger (`maxTokens`) as an alternative to `maxMessages`.
- `summarize()` is now available on every conversation memory type, not just `SummaryMemory`.
- New interception points: `onAIMemorySummarize`, `onAiDecisionStoreCreate`, `onGatewayCreate`, `onGatewaySessionCreate`, `onGatewayRegistryRegister`, `onGatewayRegistryUnregister`, `onGatewayConnect`, `onGatewayDisconnect`, `onGatewayMessageReceived`, `onGatewayMessageSent`, `onAIAgentRunCancel`, `onAIAgentRunSteer`.

### 🧠 Updated

- Default AI request timeout (`settings.timeout`) bumped from 45 to 90 seconds. A timed-out HTTP call surfaces as a confusing `JsonDeserializationError` ("Failed to parse JSON... Request Timeout") rather than a clear timeout error, and 45s was too tight for slower providers/models under load; raising the default reduces intermittent failures for CLI/`.bxs` usage. Still overridable per-request via `options.timeout` or per-provider via `settings.providers.<name>.options.timeout`.
- **Groq's default chat model** bumped from the now-deprecated `llama-3.1-8b-instant` (removed by Groq on 2026-08-16) to its recommended replacement, `openai/gpt-oss-20b`.
- OpenAI provider's default chat model bumped from `gpt-5-nano` to `gpt-5.6-luna`.
- Claude provider's default chat model bumped from `claude-sonnet-4-5` to `claude-sonnet-5`.
- `SummaryMemory`: `maxMessages` now triggers compression and `summaryThreshold` is the keep-window (previously threshold did both and `maxMessages` was unused).
- `AiMessage` escapes `${...}` inside binding values by default to prevent template-confusion injection.
- Inbound user content is now NFKC-normalized and stripped of zero-width characters by default, even without `settings.security` enabled.

### 🪲 Fixed

- **`IAiMemory.summarize()` ignored `userId`/`conversationId` scoping**, unlike every other memory method (`add`, `getAll`, `trim`, etc.). On a shared/stateless memory instance serving multiple users or conversations, calling `summarize()` always compressed whichever scope happened to resolve to the instance default — effectively collapsing all users'/conversations' history together instead of the one actually intended. `summarize( config, userId, conversationId )` now accepts the same optional `userId`/`conversationId` overrides as the rest of the interface, correctly scoping the read, the AI compression, and the persisted result (cache/file/database/session) to just that user, that conversation, or — with neither passed — the instance default, same as before. `SummaryMemory`'s auto-trigger (`trim()`) now forwards its own `userId`/`conversationId` into `summarize()` instead of dropping them. Also fixes a related gap where `SessionMemory` had no `summarize()` override at all, so any triggered summary silently never made it back into session storage. Each `summarize()` call is now serialized per `(key, userId, conversationId)` scope via a named lock, so concurrent calls for different scopes on one shared instance no longer risk clobbering each other's in-flight compression.
- **Enabling Claude extended thinking broke `aiChat()` outright.** The synchronous path read the answer as `result.content.first().text`, but with `params: { thinking: {...} }` Anthropic returns one or more `thinking` blocks _before_ the text block — so that read was null and every sync return format (`single`, `json`, `xml`, `structuredOutput`) silently produced an empty answer. Now selects the first **text** block. Bedrock had a matching hole on the streaming side: its `transformStreamChunk()` dropped any chunk with no content or finish reason, which is exactly what every chunk looks like while a model is still reasoning.
- `approve_always`/`approve_session` grants never actually persisted for async (non-CLI) gateways — missing identity on `GatewayContext` and an incomplete resume-path decision handler. Fixed; new integration test covers suspend → resume with a grant → auto-approve on a later run.
- HITL suspend/cancel/reject were silently swallowed by a closure-scoping bug in OpenAI's tool-call loop — batches now stop/skip correctly and checkpoint as expected.
- `RunControlMiddleware.afterAgentRun()` released a run's cancellation token by an unconditional registry remove rather than a compare-and-swap — two `run()`/`stream()` calls sharing a `threadId` while both were in flight (now a real scenario under `GatewaySession`'s `queue`/`interrupt` policies) could have the first call to finish evict the _other_ call's still-active token, silently breaking `cancelRun`/`steerRun` for the run still going.
- `beforeToolCall`/`afterToolCall`/`wrapToolCall` never fired for Claude, Bedrock, or Cohere (tools were invoked directly) — all three now go through the same middleware pipeline as OpenAI.
- Claude/Bedrock/Cohere tool-call context lacked normalized `toolName`/`toolArgs`, so argument-based guardrails and HITL's edit-resume path silently no-op'd for those providers.
- `MockService` streamed a non-standard chunk shape, and `AiAgent.stream()`'s middleware-stop sentinel check used unsafe dot-access; both now match production streaming behavior.
- `returnFormat: "json"`/`asJson()` returned `{}` when the reply had a ```` ```json ```` marker inside a string value or in prose, or braces before the real payload. Fence extraction is now parse-validated and the brace/bracket scan retries at each candidate; an unusable reply logs a warning instead of failing silently. ([#222](https://github.com/ortus-boxlang/bx-ai/issues/222))
- Complex struct `returnFormat` generated getter/setter names instead of property names — BoxLang class instances satisfy `isStruct()`, so `SchemaBuilder` now checks `isObject()` first throughout, including for arrays of class/struct instances. ([#182](https://github.com/ortus-boxlang/bx-ai/issues/182))
- MCP tools crashed the Claude and Bedrock providers — `BaseTool` now provides a default `getArgumentsSchema()`. ([#231](https://github.com/ortus-boxlang/bx-ai/issues/231))
- Renamed several bare `request`/`server`/`url` locals that could shadow BoxLang's reserved scopes (hygiene fix; no confirmed live bug found in this codebase).

#### AWS Bedrock

- **AWS profile-file credentials never worked**: `AwsCredentialProvider.parseCredentialsFile()` called `chr()`, which is not a BoxLang function, so every attempt to read `~/.aws/credentials` threw `Function [chr] not found` and step 3 of the documented credential chain was dead. The function had no test coverage, which is how it survived. Now uses `char()`, with tests. ([#259](https://github.com/ortus-boxlang/bx-ai/issues/259))
- **EKS Pod Identity could not authenticate through `AwsCredentialProvider`**, so `OpenSearchVectorMemory` — its only consumer — failed against any OpenSearch domain using pod-level IAM. The container credential request sent **no `Authorization` header at all**, which both EKS Pod Identity and ECS-with-`AWS_CONTAINER_CREDENTIALS_FULL_URI` require. The token is now resolved per the AWS container credential provider spec — `AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE` first (re-read on every call, since Pod Identity rotates it) then the inline `AWS_CONTAINER_AUTHORIZATION_TOKEN` — and sent with the request. ([#259](https://github.com/ortus-boxlang/bx-ai/issues/259), [#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- **`AWS_CONTAINER_CREDENTIALS_FULL_URI` was fetched verbatim while carrying a bearer token.** Plain HTTP is now restricted to loopback and the documented ECS (`169.254.170.2`) / EKS Pod Identity (`169.254.170.23`) link-local addresses; any other host must use HTTPS, and an untrusted endpoint is refused with a warning rather than being handed the token — matching the AWS SDKs' own restriction. ([#259](https://github.com/ortus-boxlang/bx-ai/issues/259))
- **Bedrock's auto-resolved credential cache never actually cached anything.** `aiService()` builds a fresh provider on every call, but `resolvedCredentials`, the negative-cache timestamp and the lock name (a `createUUID()`) were all per-instance — so the cache was written once and never read, every request re-hit the ECS/EKS container or EC2 IMDS endpoint, and the 60-second negative cache could never fire, meaning a host with no metadata service paid the full container+IMDS timeout on _every_ call rather than once a minute. Auto-resolved credentials now live in a cache shared across instances, keyed by region plus credential source, with the named lock derived from that key so concurrent refreshes for one source collapse into a single metadata round-trip while different sources don't serialize against each other. Explicit and environment credentials still bypass the whole mechanism. ([#258](https://github.com/ortus-boxlang/bx-ai/issues/258))
- **Explicit AWS credentials could be signed with an unrelated session token.** `init()` seeds the instance from the environment, so a later `configure({ awsAccessKeyId, awsSecretAccessKey })` carrying no token of its own replaced only the key pair and kept `AWS_SESSION_TOKEN` — a token belonging to different credentials. SigV4 signed the mismatched triple and AWS rejected the request. Credentials now resolve as an atomic set: an explicit access key defines the whole set, so the secret and session token come from that same source or not at all. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- Bedrock model-family detection was inconsistent across request/response/stream transforms (AI21, Cohere, legacy Mistral, and bare inference-profile ARNs could get mismatched parsing). ([#226](https://github.com/ortus-boxlang/bx-ai/issues/226))
- Bedrock's Claude request transform could throw on tool objects holding non-serializable data; now shallow-copies params instead of deep-duplicating. ([#221](https://github.com/ortus-boxlang/bx-ai/issues/221))
- Bedrock provider parity: chat events were announced under legacy `onAIRequest`/`onAIResponse` names nothing listened for, 429s weren't recognized as rate limits (no `onAIRateLimitHit`), `configure()`'s struct path skipped the settings merge, multi-block Claude responses dropped all but the first `text` block, header-only token usage reported zero, streaming logging ignored `logRequest`/`logResponse`, inference-profile ARNs routed to a non-existent path, array-shaped content corrupted Titan/Llama/Mistral requests, `onAIError` was announced twice, `checkGuardrailIntervention()` iterated an unguarded struct, and a `baseURL` path prefix was silently dropped. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- Tools and schema-typed `returnFormat` were silently dropped on non-Claude Bedrock model families; they now throw `UnsupportedProviderCapability` naming the detected family. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- Merged module-settings params never reached Bedrock's **embeddings** payload either: `chat()`/`chatStream()` merge the configured service params, but `embeddings()` did not, so a module-configured `input_type`, `dimensions` or `normalize` was silently dropped from the InvokeModel body. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- Merged module-settings params never reached Bedrock's request body: `configure()` merges `settings.defaultParams` and `settings.providers.Bedrock.params` into `variables.params`, but `variables.params` was only ever read for `.model`, so a module-configured `temperature`/`top_p`/`max_tokens` was silently dropped. `chat()`/`chatStream()` now call `mergeServiceParams( variables.params )` like every other provider (request-level params still win). ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- **`OutputGuardMiddleware` silently did nothing on Bedrock's non-Claude families**, `action: "block"` included. `afterLLMCall` hands middleware the raw provider body (as Claude, Cohere and Gemini all do), but `PromptSecurity::getResponseText`/`setResponseText` only knew the OpenAI, Claude, Gemini and Cohere-chat shapes — so Bedrock's Titan (`results[].outputText`), Llama (`generation`), Mistral (`outputs[].text`) and legacy-Cohere (`generations[].text`) bodies resolved to an empty string and every guard no-op'd. The resolver now understands those four shapes and writes back in place, so a redaction also scrubs the content reused as the assistant turn on the tool-call path. It also now reads and rewrites **every** Claude `content[]` text block rather than only the first: `transformResponseFromClaude()` joins all of them into the returned response, so a safe opening block followed by one carrying a secret was previously returned without the guard ever seeing it, and a redaction rewrote block one while leaving the secret in block two to be joined back in. Redaction collapses the text blocks into one, leaving interleaved `tool_use` blocks untouched.
- **Claude's reasoning also bypassed the guard**: `ClaudeService` attached the derived `result.reasoning` _after_ `afterLLMCall` had already run, and its streaming middleware context omitted the accumulated reasoning entirely — so both paths returned reasoning that no guard had scanned. The attach now happens before the hook fires, and the streaming context carries `reasoning`. Note that **streaming guards are detection-only, not prevention**, for reasoning and content alike and on every provider: `afterLLMCall` fires once the stream has ended, so `block` throws after the caller's callback already received the chunks and `redact` rewrites an aggregate the provider has finished emitting. Documented on `OutputGuardMiddleware`; withholding mid-stream needs a per-chunk hook, tracked separately.
- **Bedrock's `onAIChatResponse` listeners were the only consumers that never saw reasoning.** `BaseService.sendChatRequest()` normalizes reasoning ahead of its own announce so listeners and the caller share one shape, but Bedrock announced the untouched native body. The derived `reasoning` key is now attached before the announce.
- **`OutputGuardMiddleware` never inspected the model's reasoning**, so a secret Claude named while thinking and never repeated in its answer was returned to the caller unscrubbed — and because the guard bailed out on empty content, a thinking-only turn was not scanned at all. `action: "block"` never fired for it either. Reasoning is now resolved and scrubbed independently of the answer via `PromptSecurity::getResponseReasoning`/`setResponseReasoning`, covering the provider-attached derived key, the OpenAI envelope in either native spelling (`reasoning`/`reasoning_content`), and accumulated streaming reasoning. **The native `thinking` blocks are deliberately never touched**: Bedrock requires the thinking blocks of the latest assistant message to be passed back complete and unmodified within a tool-use turn, and rejects a modified block outright (`thinking or redacted_thinking blocks in the latest assistant message cannot be modified`), so the scrub lands on a derived copy that never reaches the wire while the blocks go back byte-identical. Bedrock's streaming path now also accumulates reasoning so a guard can inspect it there, and reasoning is kept strictly out of `content` throughout. ([AWS extended-thinking docs](https://docs.aws.amazon.com/bedrock/latest/userguide/claude-messages-extended-thinking.html))
- Cohere-on-Bedrock generation failures were normalized as successful empty completions: `finish_reason: "error"` (which AWS documents as "the generation could not be completed due to an error", returned with `text: ""`) produced a normal-looking response with `finish_reason: "stop"`, so callers had no way to retry or report it. It now raises `ProviderError`. `error_limit` maps to `length` (a context-limit outcome), `error_toxic` to `content_filter`, and `user_cancel` to `stop`.
- Cohere-on-Bedrock responses were normalized by the Claude transform, which looks for a `content[]` array. Command R returns `{ text }` and legacy Command returns `{ generations: [ { text } ] }`, so every reply became an empty string, and the header-backfilled token counts were reported as zero. Added `transformResponseFromCohere()` covering both shapes, reading `response.usage` back like the Mistral transform, mapping Cohere's `COMPLETE`/`MAX_TOKENS`/`ERROR_TOXIC` onto OpenAI finish reasons, and logging rather than silently returning empty when a body matches neither shape. **Note:** this is the response half only — `transformRequestForModel()` still deliberately sends Cohere a Claude-shaped request, so Cohere-on-Bedrock is not yet functional end to end; a dedicated request transform is tracked separately.
- **Four Bedrock response-header reads were not normalized for array-shaped multi-value headers**, unlike every other header read in the provider. `checkGuardrailIntervention()` read `x-amzn-bedrock-guardrailaction` raw, so an array-shaped header turned the `findNoCase()` below it into an `arrayFindNoCase()` against header values and silently missed the intervention it exists to report. `retryAfter` in the `onAIRateLimitHit` payload had the same gap in all three 429 handlers (chat, stream, embeddings), so a rate-limit-aware retry middleware doing `val( retryAfter )` would get `0` instead of the real backoff. All four now go through `firstHeaderValue()`. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- **Bedrock reported reasoning only when streaming.** Upstream normalized reasoning onto `choices[].message.reasoning` (sync) / `choices[].delta.reasoning` (stream) and patched Bedrock's _stream_ path, but Bedrock overrides `chat()` wholesale, so it never passes through `BaseService.sendChatRequest()` where `normalizeReasoningMessage()` runs — and its Claude response transform filtered content to `type == "text"`, dropping `thinking` blocks entirely. Claude-on-Bedrock extended thinking is now surfaced as `message.reasoning` (joined across multiple thinking blocks, never folded into `content`), and OpenAI-shaped Bedrock models answering with a native `reasoning_content` — DeepSeek-on-Bedrock — are normalized too, since `transformResponseFromOpenAI()` returns already-OpenAI-shaped bodies verbatim. The key is **omitted** when the model didn't think, matching the contract's "absence is normal". ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))
- **`beforeLLMCall` middleware could not mutate the request body on Bedrock's streaming path**: `sendBedrockStreamRequest()` serialized `dataPacket` to JSON _before_ firing the hook, so anything the hook changed was signed and sent as the pre-hook body. The sync path already ordered these correctly. Serialization now happens after the hook, as it does in every other provider. ([#227](https://github.com/ortus-boxlang/bx-ai/issues/227))

### 🔐 Security Fixes

- Gemini's API key was leaking into logs via the request URL (`?key=...`). Key is now request-local, and `PromptSecurity::redactURLSecrets()` masks key/token/secret query params in any logged endpoint as defense in depth.

## [3.3.2] - 2026-06-19

### 🪲 Fixed

- **Claude structured output via synthetic tool**: Claude models lack OpenAI-style `response_format`, so structured output was silently unsupported — the schema was never sent and `populateStructuredOutput()` failed parsing the model's prose. Fixed by injecting a synthetic `structured_output` tool (requested schema as `input_schema`), pinning `tool_choice` to it, and routing the returned `tool_use.input` through `populateStructuredOutput()`. Now fails loud with `StructuredOutputError` + ai-log when the forced tool block is absent (max_tokens truncation / refusal / tool_choice not honored) instead of feeding prose into the JSON populator. Adds deterministic, credential-free tests (beforeLLMCall packet capture + wrapLLMCall canned-response extraction/throw) for both providers, plus a live Bedrock structured-output test. [#198](https://github.com/ortus-boxlang/bx-ai/issues/198)

## [3.3.1] - 2026-06-03

### 🪲 Fixed

- **`@AITool` scan generates wrong parameter schema**: `aiToolRegistry().scanClass()` was wrapping annotated methods in a generic `(args) =>` lambda. `getArgumentsSchema()` introspected that wrapper and produced a single `args` property instead of the actual method parameters (e.g., `orderId`), and the `required` array was always empty for scanned tools. Fixed by storing the original method's parameter metadata (`name`, `type`, `required`) on the `ClosureTool` via `setMethodParameters()` and using it during schema generation when present. The wrapper lambda was also corrected to forward named arguments via the `arguments` scope, ensuring invocation works correctly once the schema exposes real parameter names.

## [3.3.0] - 2026-05-30

### 🥊 Added

- **BedrockService Tool-Use Support for Claude Models (#190)**: AWS Bedrock's Claude models now support native tool/function calling, matching the feature set of the direct Anthropic API.
  - `formatToolsForClaude()` converts OpenAI-compatible tool schemas to the Claude-native `input_schema` format.
  - `executeBedrockTool()` processes Claude `tool_use` blocks, invokes the registered tool, and appends `tool_result` messages back into the conversation.
  - Multi-turn tool conversations are preserved by correctly handling structured content (arrays of `tool_use`/`tool_result` blocks) without flattening them via `toString()`.
  - New integration tests in `BedrockTest.java` covering tool-enabled chat and multi-turn tool interactions.

### 🪲 Fixed

- **MCPRequestProcessor CORS parameter collision**: Renamed the `mcpServer` parameter in `handleCORSPreflight()` to `targetServer` to avoid a case-insensitive name collision with the `MCPServer` import, which caused the stricter BoxLang compiler to reject the file and 500 every MCP request.

### 🧠 Updated

- Removed obsolete scheduler test stubs (`DataProcessingScheduler.bx`, `ReportingScheduler.bx`).
- Added Spreadsheet Loader integration documentation to the README.

## [3.2.0] - 2026-05-14

### 🥊 New Features

- **Web Search Tools & BIF**: New `aiWebSearch()` BIF and `WebSearchTools` class providing multi-provider web search for AI agents.
  - **`aiWebSearch(query, params, options)`** BIF — simple entry point for web search (renamed from `webSearch()`).
  - **`webSearch@bxai` tool** — auto-registered AI tool enabling agents to search the web during conversations.
  - **`aiWebSearchAsync(query, options)`** BIF — non-blocking variant returning a `BoxFuture` resolved on the `io-tasks` executor (renamed from `webSearchAsync()`); all providers also expose `searchAsync()` directly.
  - **`searchAsync(query, options)`** — all search providers now expose a non-blocking async variant that returns a `BoxFuture` resolved on the `io-tasks` executor.
  - **5 web search interception points** — full observability into the search pipeline via `BoxRegisterInterceptor()`:
    - `beforeAIWebSearch` — fired before any search executes (provider, query, options)
    - `afterAIWebSearch` — fired after search completes (results + `cached: boolean` flag for future caching support)
    - `onAIWebSearchRequest` — fired immediately before the HTTP/API request is sent (url, method, headers)
    - `onAIWebSearchResponse` — fired after a successful HTTP/API response is received (statusCode, response)
    - `onAIWebSearchError` — fired on any search failure before the exception propagates (error)
  - **6 search providers** via interface-driven design (`IWebSearch`):
    - **Brave** — official API, free tier 2K queries/mo, set `BRAVE_API_KEY` env var
    - **Google Custom Search** — best result quality, requires `GOOGLE_API_KEY` + `GOOGLE_SEARCH_ENGINE_ID`
    - **Tavily** — AI-optimized search, free tier 1K queries/mo, set `TAVILY_API_KEY` env var
    - **Exa** — neural/semantic search engine built for AI, set `EXA_API_KEY` env var; supports `type: keyword|neural|magic`, `country`, and `language` filters
    - **HTTP** — (Default) generic URL fetcher for direct page retrieval
  - **Consistent result format** — all providers return `[{title, url, snippet, publishedDate, domain, score, thumbnail, language}]` regardless of underlying API.
  - **Three-tier API key resolution** — constructor config → module settings → environment variables.
  - **ModuleConfig settings** — `webSearch` section for global configuration (default provider, max results, timeout, API keys including `exaApiKey`, logging).
  - **All HTTP calls centralized** in `BaseSearch` for consistent logging, error handling, and proxy support.

- **MCP Server IP Allowlist & Proxy-Aware Client IP Extraction**: `MCPServer` now supports IP-based access control with automatic client IP resolution from common proxy headers.
  - **`withAllowedIPs(ips)`**: Configure allowed IP addresses or CIDR ranges. Pass empty array to allow all (default).
  - **`addAllowedIP(ip)` / `clearAllowedIPs()`**: Incremental allowlist management.
  - **`hasAllowedIPs()`**: Check if IP filtering is active.
  - **`verifyClientIP(clientIP, requestData)`**: Validate a client IP against the allowlist with exact match and CIDR range support.
  - **`getClientIP(requestData)`**: Extract client IP from trusted proxy headers (`X-Forwarded-For`, `CF-Connecting-IP`, `True-Client-IP`, `X-Real-IP`) with fallback to `cgi.REMOTE_ADDR` for direct connections.
  - **CIDR range matching**: Support both individual IPs (`192.168.1.100`) and CIDR blocks (`192.168.0.0/24`) for IPv4 and IPv6.
  - **IP filter failure tracking**: Rejected IP checks recorded in `MCPServerStats.security.ipFilterFailures` counter and exposed in `getStats()` / `getSummary()`.
  - **Security rejection**: Denied IPs return HTTP 403 Forbidden with `INVALID_REQUEST` JSON-RPC error code.

- **Fluent Builder API for Audio BIFs**: `aiSpeak()`, `aiTranscribe()`, and `aiTranslate()` now
  support a fluent builder API. Calling any of these BIFs with no arguments returns the request
  object for chaining.
  - **`AiSpeechRequest`** gains:
    - `of(text)` static factory
    - `.text()`
    - `.model()`
    - `.provider()`
    - `.apiKey()`
    - `.voice()`
    - `.speed()`
    - `.instructions()`
    - `.outputFile()`
    - `.outputFormat()`
    - `.timeout()`
    - gender shortcuts (`.male()`, `.female()`)
    - format shortcuts (`.asMP3()`, `.asWav()`, `.asFlac()`, `.asOpus()`, `.asPCM()`)
    - `.withParams()`
    - `.withOptions()`
    - `.withLogging()`
    - `.speak()` terminator
  - **`AiTranscriptionRequest`** gains:
    - `of(audio)` static factory
    - `.file(path)`
    - `.url(url)`
    - `.data(binary)`
    - `.model()`
    - `.provider()`
    - `.apiKey()`
    - `.language()`
    - `.inputFormat()`
    - `.timeout()`
    - timestamp shortcuts (`.withWordTimestamps()`, `.withSegmentTimestamps()`, `.withTimestamps()`)
    - `.diarize()`
    - format shortcuts (`.asJSON()`, `.asText()`, `.asVerboseJSON()`, `.asSRT()`, `.asVTT()`)
    - `.withParams()`
    - `.withOptions()`
    - `.withLogging()`
    - dual terminators `.transcribe()` and `.translate()`

- **Image Generation — `aiImage()`**: New BIF for generating images from text prompts using any provider that implements `IAiImageService`.
  - **`aiImage( prompt, params, options )`** BIF: Generate one or more images from a text description. Returns an `AiImageResponse` (with `hasImages()`, `getCount()`, `getFirstURL()`, `getFirstBase64()`, `getRevisedPrompt()`, `saveToFile()`, `saveAllToDirectory()`, `toDataURI()`, `getMimeType()`, `toStruct()`) or saves directly to a file via `options.outputFile`.
  - **`IAiImageService`** interface: New capability interface implemented by providers that support text-to-image generation (`generateImage()`).
  - **`AiImageRequest`** object: Carries prompt, n, size, quality, style, instructions, outputFormat, and outputFile. All fields fluent via BoxLang property conventions.
  - **`AiImageResponse`** object: Wraps one or more generated images, each as a struct with `url`, `data` (binary), `mimeType`, and `revisedPrompt`. Convenience methods for saving, encoding, and embedding as data URIs.
  - **Provider support**:
    - **OpenAI** — `gpt-image-1` (default) and DALL-E models via `/v1/images/generations`. Supports quality/style/size controls and format/compression parameters.
    - **Gemini** — Imagen 3 (`imagen-3.0-generate-008`) via the Gemini API predict endpoint. Returns binary image data directly; `size` maps to aspect ratio (1:1, 16:9, 9:16).
    - **Grok (xAI)** — `grok-2-image` via `https://api.x.ai/v1/images/generations` (OpenAI-compatible format).
    - **OpenRouter** — FLUX Schnell (default) and many other image models via `https://openrouter.ai/api/v1/images/generations` (OpenAI-compatible format).
  - **4 new interception points**: `beforeAIImageGeneration`, `afterAIImageGeneration`, `onAIImageRequest`, `onAIImageResponse`.
  - **`image` settings block** in module config: `defaultProvider`, `defaultApiKey`, `defaultModel`, `defaultSize`, `defaultQuality`, `defaultStyle`, `defaultInstructions`.
  - **`generateImage@bxai` agent tool**: New `ImageTools` class (`models/tools/image/ImageTools.bx`) auto-registered in the global tool registry at module startup. Generates an image from a text prompt, saves to a file (auto-generates a temp file when no `outputFile` is supplied), and returns the absolute path. Opt-in: `aiAgent( tools: [ "generateImage@bxai" ] )`.

- **MCP Server Observability & Analytics Improvements**
  - Multiple gaps in the MCP server's observability and analytics have been addressed.
  - **Thread-safety fix**: `byMethod`, `byTool`, `byUri`, `byName`, and `byCode` counters in `MCPServerStats` were plain struct mutations happening outside any lock, causing silent lost updates under concurrent load. All are now wrapped in dedicated named locks.
  - **Security failure tracking**: Basic auth rejections, API key rejections, and body-size violations now increment dedicated `AtomicInteger` counters (`security.authFailures`, `security.apiKeyFailures`, `security.bodySizeViolations`) visible in `getStats()` and `getSummary()`. `MCPServer` exposes a `recordSecurityFailure(type)` method for processor delegation.
  - **Paused-request stats**: Requests rejected due to `SERVER_PAUSED` are now recorded in stats (previously they were silently dropped from all counters).
  - **`onMCPError` for METHOD_NOT_FOUND**: The `default:` switch case was the only error path that never fired the `onMCPError` interception point. Fixed.
  - **Per-tool error tracking**: `handleToolCall()` now records a tool error via `recordToolError()` before rethrowing any exception. `MCPServerStats` gains `byTool[name].errors` and an `errors.byTool` roll-up counter.
  - **Active concurrent request counter**: `MCPServerStats` gains an `activeRequests` `AtomicInteger`; `handleRequest()` increments it on entry and decrements it in a `finally` block. Exposed in `getStats()` and `getSummary()`.
  - **Requests-per-minute rate**: `getSummary()` now includes `requestsPerMinute` calculated from uptime and total request count.
  - **X-Request-ID correlation**: `HTTPTransport` reads the `X-Request-ID` request header (or generates a UUID if absent); `StdioTransport` always generates one. The ID is echoed as `X-Request-ID` in the response headers and included in `onMCPRequest` and `onMCPResponse` event payloads.

- **Agent Registry**
  — New `AIAgentRegistry` singleton (access via `aiAgentRegistry()` BIF) modeled after `AIToolRegistry`. Allows users to explicitly register `AiAgent` instances for centralized discoverability, observability, and analytics.
  - `aiAgentRegistry().register( agent, module )` — register an `AiAgent` instance with optional module namespace. Key convention: `agentName` or `agentName@moduleName`.
  - `aiAgentRegistry().unregister( key )` / `unregisterByModule( module )` — remove agents from the registry.
  - `aiAgentRegistry().resolveAgents( array )` — lazily resolve a mixed array of string keys and `AiAgent` instances into `AiAgent[]`.
  - `aiAgentRegistry().listAgents()` — returns a struct of all registered agents mapped to `{ name, description, module }` for analytics dashboards and introspection.
  - `aiAgentRegistry().getAgentInfo( key )` — returns `{ name, description, module }` for a single registry key.
  - Two new interception points: `onAIAgentRegistryRegister`, `onAIAgentRegistryUnregister` — fired on every register/unregister operation for external observability hooks.
  - `aiAgent()` BIF gains two new parameters: `register: false` (opt-in flag) and `module: ""` — when `register: true` the agent is automatically placed in the registry at creation time. Defaults to `false` to prevent memory leaks from sub-agents and throwaway agents.

- **MCP Client Stats & Observability**
  - `MCPClient` now tracks internal usage and performance metrics via a new `MCPClientStats` instance (using atomic variables for thread safety).
  - `getStats()` — returns a fully serializable struct with call totals, per-operation-type breakdowns, response time avg/min/max, per-tool invocation stats (`count`, `totalTime`, `avgTime`), per-URI resource counts, per-name prompt counts, and error tracking.
  - `getSummary()` — lightweight summary with `totalCalls`, `successRate`, `avgResponseTime`, per-type totals, `totalErrors`, and `lastCallAt`.
  - `resetStats()` — resets all counters to zero (fluent).
  - Three new interception points fired from every HTTP call:
    - `onMCPClientRequest` — fires before the HTTP request with `{ client, baseURL, operation, name, requestBody }`.
    - `onMCPClientResponse` — fires on success with `{ client, baseURL, operation, name, response, executionTime, statusCode }`.
    - `onMCPClientError` — fires on HTTP errors (bad status / JSON-RPC error) and on network-level exceptions with `{ client, baseURL, operation, name, error, statusCode, executionTime }` (includes `exception` key when fired from a `catch` block).
  - Every operation type is tracked: `tool` (covers `listTools` + `send`), `resource` (covers `listResources` + `readResource`), `prompt` (covers `listPrompts` + `getPrompt`), `discovery` (`getCapabilities`).

- **MCP Server Pause/Resume**
  - `MCPServer` now supports pausing and resuming via `pause()` and `resume()` fluent methods. While paused, the server remains registered in the global registry but rejects all incoming JSON-RPC requests (except `ping`) with a `SERVER_PAUSED` error (code `-32005`). This lets an admin interface or AI service temporarily halt a server without destroying its configuration, tools, resources, or prompts. Resume restores normal request handling instantly.
  - `pause()` — pause the server; fires `onMCPServerPause` interception point.
  - `resume()` — resume the server; fires `onMCPServerResume` interception point.
  - `isPaused()` — returns `true` if currently paused.
  - `getSummary()` now includes a `paused` boolean field.
  - New `SERVER_PAUSED: -32005` error code added to `RPC_ERROR_CODES`.
  - Two new interception points registered: `onMCPServerPause`, `onMCPServerResume`.

### 🧠 Improvements

- BoxLang 1.13.0 testing.
- You can now get the binded system message from an agent via `agent.buildSystemMessage()` for debugging and inspection.
- An agent config now includes the `systemMessage` property
- **Type-aware tool schemas**: `ClosureTool.getArgumentsSchema()` now maps BoxLang parameter types to their correct JSON Schema types instead of hard-coding everything as `"string"`. `numeric`/`integer`/`float`/`double` → `"number"`, `boolean` → `"boolean"`, `array` → `"array"` (with `"items": {}`), `struct` → `"object"`. Untyped params default to `"string"`. This means the AI receives accurate type hints and sends native JSON types (booleans, numbers, arrays, objects) instead of string-encoded values.

### 🪲 Fixed

- `ClosureTool.doInvoke()`: MCP clients that send JSON fields as real objects/arrays (instead of pre-stringified JSON) caused a "Can't cast Struct to a string" error before the callable ran. The fix walks the callable's declared parameters and `jsonSerialize()`s any non-simple value whose declared type is `string`, keeping the schema contract intact while accepting both wire formats. Callables that declare `struct`, `array`, or `any` parameters are left untouched.

## [3.1.0] - 2026-04-16

### 🥊 New Features

- **Audio Support — Text-to-Speech, Transcription, and Translation**:
  - **`aiSpeak( text, params, options )`** BIF: Convert text to speech using any provider that supports TTS. Returns an `AiSpeechResponse` (with `hasAudio()`, `saveToFile()`, `getBase64()`, `getMimeType()`, `getSize()`) or saves directly to a file via `options.outputFile`.
  - **`aiTranscribe( audio, params, options )`** BIF: Transcribe audio (file path, URL, or binary) to text. Returns the transcript string by default or a full `AiTranscriptionResponse` when `options.returnFormat = "response"`.
  - **`aiTranslate( audio, params, options )`** BIF: Translate non-English audio to English text using supported providers.
  - **`IAiSpeechService`** interface: Implemented by providers that support TTS (`speak()`).
  - **`IAiTranscriptionService`** interface: Implemented by providers that support STT (`transcribe()` + `translate()`).
  - **Provider support**: OpenAI (TTS + STT), Mistral/Voxtral (TTS + STT), Groq/Whisper (STT + translation), xAI/Grok (TTS), Gemini (TTS + STT), ElevenLabs (TTS + STT — new dedicated audio provider).
  - **`ElevenLabsService`**: New provider supporting high-quality TTS via `eleven_multilingual_v2` and STT via `scribe_v1`. Use `aiService("elevenlabs", apiKey)`.
  - **6 new interception points**: `beforeAISpeech`, `afterAISpeech`, `beforeAITranscription`, `afterAITranscription`, `beforeAITranslation`, `afterAITranslation`.
  - **`audio` settings block** in module config: `defaultVoice`, `defaultOutputFormat`, `defaultSpeechModel`, `defaultTranscriptionModel`.

- **Audio Agent Tools — `speak@bxai`, `transcribe@bxai`, `translate@bxai`**: New `AudioTools` class (`models/tools/audio/AudioTools.bx`) auto-registered in the global tool registry at module startup. `speak@bxai` converts text to speech and returns the saved file path (auto-generates a temp file when no `outputFile` is supplied). `transcribe@bxai` transcribes a local file or URL to plain text. `translate@bxai` translates any-language audio to English text. Opt-in by name: `aiAgent( tools: [ "speak@bxai", "transcribe@bxai", "translate@bxai" ] )`.

- **FileSystem Agent Tools** — New `FileSystemTools` class (`models/tools/filesystem/FileSystemTools.bx`) with 19 `@AITool`-annotated methods covering the full filesystem lifecycle. **NOT auto-registered** — opt-in only via `aiToolRegistry().scanClass()` so agents never get filesystem access unless explicitly granted. Supports a path-guard constructor (`allowedPaths: [...]`) that canonicalizes and validates every path argument before execution, blocking directory-traversal attacks. Tool keys: `readFile@bxai`, `readMultipleFiles@bxai`, `writeFile@bxai`, `appendFile@bxai`, `editFile@bxai`, `fileMetadata@bxai`, `pathExists@bxai`, `deleteFile@bxai`, `moveFile@bxai`, `copyFile@bxai`, `searchFiles@bxai`, `listAllowedDirectories@bxai`, `listDirectory@bxai`, `directoryTree@bxai`, `createDirectory@bxai`, `deleteDirectory@bxai`, `zipFiles@bxai`, `unzipFile@bxai`, `checkZipFile@bxai`.

- **Async Runnables and Parallel Execution**:
  - **`runAsync()` on all runnables** (`IAiRunnable`, `AiBaseRunnable`): Every runnable now has a non-blocking `runAsync(input, params, options)` method that dispatches execution to the `io-tasks` virtual thread pool and returns a `BoxFuture`. Mirrors the existing `aiChatAsync`, `loadAsync()`, and `seedAsync()` patterns throughout the module.
  - **`AiRunnableParallel` class** (`models/runnables/AiRunnableParallel.bx`): New runnable that accepts a named struct of runnables, fans them out concurrently via `runAsync()`, and returns a `{ name: result }` struct once all futures complete. Mirrors LangChain's `RunnableParallel` — a structural parallel composition primitive that integrates cleanly into the existing pipeline system via `.to()`, `.run()`, and `.runAsync()`.
  - **`aiParallel()` BIF**: Creates an `AiRunnableParallel` from a named struct of runnables. `aiParallel({ summary: summaryAgent, analysis: analysisAgent }).run("document")` runs both concurrently and returns `{ summary: "...", analysis: "..." }`.

### 🪲 Fixed

- `chatStream()` across all providers never fires the onAITokenCount event, making streaming calls completely invisible to usage tracking, billing, and monitoring. The non-streaming chat() path fires it correctly.
- `AiModel.stream()`: inject agent and model middleware into `chatRequest`, matching the existing pattern in `run()`
- `DockerModelRunnerService`: capture arguments into local vars before `retryOnModelLoading` closure to prevent `ArgumentsScope` resolution failure
- `OpenAIService.chat()`: capture `chatRequest` before nested `.each()` closures for tool calling
- `OpenAIService.chatStream()`: scope callback and `chatRequest` for `sendStreamRequest` call and tool-calling `.each()` closure
- `CohereService.chat()`: capture `chatRequest` before `.map()` tool closure
- `ClaudeService`, `GeminiService`, `CohereService`, and `BedrockService` `chat()` methods called `sendChatRequest()` / `sendBedrockRequest()` directly, silently bypassing the entire `wrapLLMCall` middleware chain. `beforeLLMCall`, `wrapLLMCall`, and `afterLLMCall` hooks (including `FlightRecorderMiddleware`, retry wrappers, and any custom LLM wrappers) never fired for these providers.
- Standardized the data for the `onAITokenCount` event and add missing event on the following services: `BedrockService, ClaudeService, CohereService, GeminiService`
- MCPServer `scan()` and `scanClass()` where not working accordingly with all cases and permutations.
- Invalid location of directory for flight recorder tapes
- `aiAgent()` bif, `skills, availableSkills` can now be an array or a single skill, we will normalize it to an array internally. This allows for more flexible agent construction with a single skill without needing to wrap it in an array.
- `ModuleConfig.bx` listens now to `onRuntimeStart()` in order to setup skills and more, so caches and other things are properly loaded before the modules.
- Docker Service issues with interface upgrades from previous version.

## [3.0.0] - 2026-04-02

### Added

- **AI Skills system** (`aiSkill()` BIF + `withSkills()` / `withAvailableSkills()` APIs on `AiModel` and `AiAgent`): Composable, reusable knowledge blocks — following the [Claude Agent Skills open standard](https://www.anthropic.com/news/agent-skills) — that can be injected into any model or agent system message at runtime.
  - **`aiSkill( path | name, description, content, recurse )`** — Creates or discovers `AiSkill` instances. Pass a file path to load a single `SKILL.md`, a directory path to auto-discover all skills recursively, or `name`/`description`/`content` for inline definitions with no files needed.
  - **`aiGlobalSkills()`** — Returns the globally shared pool of skills auto-injected into every new agent's `availableSkills` pool. Populated via `ModuleConfig.bx` → `settings.globalSkills`.
  - **Always-on skills** (`withSkills()` / `addSkill()`): Full skill content is injected into the system message on every call. Best for small, universally relevant guidance.
  - **Lazy skills** (`withAvailableSkills()` / `addAvailableSkill()`): Only a compact index (name + description) is included in the system message. The LLM calls the auto-registered `loadSkill( name )` tool to fetch full content on demand. Best for large or rarely needed skill libraries.
  - **`activateSkill( name )`** — Moves a skill from the lazy pool to always-on, promoting it for the rest of the session.
  - **`buildSkillsContent()`** — Renders the combined skills system-message block for inspection or custom injection.
  - **SKILL.md format**: Each skill lives in its own subdirectory under `.ai/skills/`. The file is Markdown with an optional YAML frontmatter block containing `description`. The body is the instruction content. If frontmatter is absent, the first paragraph of body text is used as the description.
  - **`AiModel` and `AiAgent` `getConfig()`** now include `activeSkillCount`, `availableSkillCount`, and `skills` (a struct with `activeSkills` and `availableSkills` name/description arrays) for full introspection.
  - **`aiAgent()` BIF** gains `skills: []` and `availableSkills: []` construction-time parameters. Global skills from `aiGlobalSkills()` are automatically prepended to every new agent's available pool.
  - **`aiModel()` BIF** gains a `skills: []` construction-time parameter.
- **MCP server seeding for agents and models**: Agents and models can now be seeded directly with one or more MCP servers. All tools exposed by those servers are automatically discovered via `listTools()` and registered as `MCPTool` instances — no manual Tool construction required.
  - New `MCPTool` class (`models/tools/MCPTool.bx`) implements `ITool` by proxying a single MCP server tool. It converts the MCP `inputSchema` to the OpenAI function-calling schema format and forwards invocations to the server via `MCPClient.send()`.
  - New `withMCPServer( server, config )` fluent method on `AiAgent` and `AiModel`. Accepts a URL string or a pre-configured `MCPClient` instance. Optional `config` struct supports `token`, `timeout`, `headers`, `user`, and `password`.
  - New `withMCPServers( servers )` fluent method on `AiAgent` and `AiModel` for seeding from multiple servers in one call. Each entry can be a URL string, a config struct `{ url, token, timeout, … }`, or a pre-configured `MCPClient`.
  - New `listMcpServers()` method on `AiAgent` and `AiModel` returns the list of currently connected MCP servers with their exposed tools for introspection and debugging.
  - `aiAgent()` and `aiModel()` BIFs gain an `array mcpServers = []` parameter so servers can be provided at construction time.
  - `AiAgent` now tracks connected MCP servers in a `mcpServers` property (`[{ url, toolNames }]`). This list is automatically injected into the system prompt so the LLM can correctly answer questions like _"what MCP servers are you connected to?"_ and _"which tools came from which server?"_
  - New `listTools()` method on `AiAgent` returns `[{ name, description }]` for all registered tools — useful for programmatic introspection.
  - `AiAgent|AiModel.getConfig()` now includes `tools` (full name/description list) and `mcpServers` (server URL + tool-name list) alongside the existing `toolCount`.
- **Global AI Tool Registry**: New singleton `AIToolRegistry` (accessible via `aiToolRegistry()` BIF) provides a module-scoped registry for AI tools. Tools can be registered by name with optional module namespacing (e.g. `now@bxai`), discovered at runtime by bare name or full key, and resolved lazily before LLM requests via `aiToolRegistry().resolveTools()`. This means tools can be referenced by string name in `params.tools` arrays and resolved automatically rather than requiring live object references.
- **`BaseTool` abstract base class**: All tool implementations now extend `BaseTool`, which provides the shared invocation lifecycle (firing `beforeAIToolExecute` and `afterAIToolExecute` interception events), result serialization (primitives pass through, complex values serialize to JSON), and the fluent `describeArg()` / `describe[ArgName]()` schema annotation syntax.
- **`ClosureTool` class**: Replaces the retired `Tool.bx`. A `BaseTool` subclass backed by any closure or lambda. Auto-introspects the callable's parameter metadata to generate an OpenAI-compatible function schema. Receives the originating `AiChatRequest` as `_chatRequest` for context-aware closures.
- **`CoreTools` built-in tools**: Ships two tools out of the box. `now` (registered automatically as `now@bxai` on module load) returns the current date/time in ISO 8601 — ideal for giving the AI temporal awareness. `httpGet` (opt-in only, **not** auto-registered for security) fetches any URL via HTTP GET. Register it explicitly if your application requires web access.
- **Lazy tool resolution**: `params.tools` arrays in `aiChat()`, `aiModel().run()`, and `aiAgent().run()` now accept string registry keys alongside live `ITool` instances. `AIToolRegistry::resolveTools()` converts any string keys to their registered `ITool` before the request is sent.
- Two new interception points: `onAIToolRegistryRegister` and `onAIToolRegistryUnregister`.
- Structured output for ollama tools, allowing for more complex and rich tool responses that can include multiple fields and nested data instead of just a single string output.
- Streaming tools for ollama, allowing tools to return data in a streaming fashion for real-time processing and response generation.
- Tools can now have non-required arguments in their schema
- Tools can now access the full `AiChatRequest` object during invocation, allowing for more complex and context-aware tool behavior. They receive a `_chatRequest` argument that includes all the properties of the original request, such as `messages`, `params`, `options`, and more. This enables tools to make informed decisions based on the full conversation context and request configuration.
- HuggingFace embeddings support
- Ability to send a custom URL to the different senders in the base service.
- Middleware support for `AiModel` and `AiAgent`, with agent middleware prepended ahead of model middleware.
- Provider lifecycle hooks in `preRequest()`, `postResponse()`,for any custom logic before and after requests to change the shape of the request or response, log additional data, etc.  These hooks are provider-specific and allow for custom behavior without needing to override the entire `sendChatRequest()` method.
- **Per-call identity routing on all memory types**: `add()`, `getAll()`, `clear()`, `trim()`, `seed()`, and related methods on every `IAiMemory` and `IVectorMemory` implementation now accept optional `userId` and `conversationId` arguments. This follows the Spring AI `ChatMemory` pattern — a single memory instance can safely serve multiple tenants without creating a new instance per user. Construction-time values remain as fallbacks.
- **Provider capability interfaces**: New `models/providers/capabilities/` package introduces `IAiChatService` and `IAiEmbeddingsService` — scoped interfaces that let providers declare exactly which operations they support at the type level rather than through runtime throws.
- **`getCapabilities()` / `hasCapability()` on all providers**: Every provider now exposes `getCapabilities()` (returns `["chat", "stream", "embeddings", ...]`) and `hasCapability( "chat" )` for clean, self-documenting runtime introspection. These are backed by `isInstanceOf()` checks and stay automatically in sync with the `implements` declarations on each provider — no maintenance required.
- **`AiAgent` parent-child hierarchy**: `AiAgent` now tracks its position in a multi-agent tree through a `parentAgent` property and a full set of hierarchy helpers:
  - `setParentAgent(parent)` — assign a parent with self-reference and cycle-detection guards
  - `clearParentAgent()` — detach from a parent
  - `hasParentAgent()` — returns `true` if the agent has a parent
  - `isRootAgent()` — returns `true` for top-level agents
  - `getRootAgent()` — walks up the tree and returns the root agent
  - `getAgentDepth()` — returns the nesting depth (0 = root, 1 = direct child, …)
  - `getAgentPath()` — returns a slash-delimited path string, e.g. `/coordinator/researcher`
  - `getAncestors()` — returns an ordered array `[immediateParent, …, root]`
  - `addSubAgent()` now automatically calls `setParentAgent(this)` on the sub-agent
  - `setSubAgents()` now calls `clearParentAgent()` on replaced sub-agents before replacing them
  - `getConfig()` now includes `parentAgent` (name string), `agentDepth`, and `agentPath`

### Changed

- Refactored all runnable objects to the `runnables` folder. This includes `AiModel`, `AiAgent`, and `AiMessage`. This better reflects their purpose as executable entities that can be run with different inputs, and allows for a cleaner separation between the core service logic and the runnable wrappers.
- Refactored the `BaseService` to be truly a base and move all OpenAI specific logic to `OpenAIService`, which now serves as the default provider implementation. This allows for cleaner implementations of other providers that don't need to override every method.
- **`AiAgent` is now fully stateless**: `userId`, and `conversationId` are resolved per-call from the `options` argument passed to `run()` and `stream()`, eliminating shared-state concurrency bugs in multi-user deployments.  Seeding a memory with `userId` and `conversationId` is still supported, but these values will be overridden by any values passed in at call time.
- `resume()` and `resumeStream()` now require `threadId` as an explicit `required string` argument instead of defaulting to the former instance property.
- **`IAiService` contract trimmed**: The base interface now declares only identity/configuration/capability-discovery methods (`getName()`, `configure()`, `getCapabilities()`, `hasCapability()`). The operation methods (`invoke()`, `invokeStream()`, `embeddings()`) have moved to their respective capability interfaces where they belong.
- **`VoyageService` now extends `BaseService` directly** and implements only `IAiEmbeddingsService` — it no longer extends `OpenAIService` with stubbed-out chat methods that threw at runtime. The type system now enforces the embeddings-only constraint at compile time.
- **`aiChat()`, `aiChatStream()`, and `aiEmbed()` BIF guards**: Each BIF now checks the provider implements the required capability interface before attempting the call and throws a clear `UnsupportedCapability` exception instead of a cryptic provider error. Zero breaking changes to public BIF signatures.

### Improvements

- Renamed `BaseService.sendRequest()` to `sendChatRequest()`.
- Reduced duplicate payload fields in `onAITokenCount`.

### Fixed

- Model and Agent streaming was not announcing global pre/post events
- Changelog corruption due to merge conflict.
- MCP requestId null scope crash on JSON-RPC notifications for MCP servers
- MiniMax chat errors (`base_resp.status_code != 0`) now surface correctly.
- **`OllamaService` stale `postEmbeddingResponse()` hook**: The old hook was never wired to the current `BaseService` lifecycle and silently did nothing. Replaced with the proper `postResponse( aiRequest, dataPacket, result, operation )` override that guards on `operation != "embeddings"`, identical to how every other dual-capability provider handles this.

## [2.4.0] - 2026-02-20

### Added

- **MiniMax AI Provider**: Added support for [MiniMax](https://platform.minimax.io/) AI service with chat, streaming, and embeddings support. Use the `minimax` provider name and set your API key via the `MINIMAX_API_KEY` environment variable.
- Updated `getConfig()` to not show sensitive info.

### Fixed

- BoxLang static constructs instead of inline to avoid issues with never versions.

## [2.3.0] - 2026-02-18

### Added

- **Pipeline `_input` System Variable**: Auto-inject previous stage output into message templates via `${_input}`. For struct outputs, individual fields are flattened as `${_input_fieldName}` for template access. Enables clean, composable multi-stage AI pipelines without manual transformation steps.
- `aiTransform()` needd to process instances of `AiTransformRunnable` and `BaseTransformer` classes, allowing for more flexible and reusable transformation logic.
- Stricter and more defensive code when doing tool calling, to prevent errors when tools are called with invalid arguments or when the tool execution fails.

### Fixed

- Tool calling with streaming was not working because the tools were being executed in a different context that didn't have access to the request. Now the request is properly passed to the tool execution context, allowing tools to be called and executed correctly during streaming.
- Agent stream() was not passing tools the correct request, now it does.
- scoping issue on Agent streaming
- fixed BaseMemory getRecent() where limit was not being used
- SummaryMemory was not trimming messages when the summary threshold  was exceeded, and it was recursing forever on summary. Now it properly trims messages until it gets under the threshold, then summarizes and adds the summary message back in.
- BaseTransformer was missing it's internal constructor
- Default for `config` on all `BaseTransformer` classes was missing.
- Fixed a bug where if the `aiTransform()` BIF was called with a non-string or closure, the `throw()` was invalid.

## [2.2.0] - 2026-02-16

### Added

- Consolidated AI request/response logging with execution time metrics for better performance insights.
- Improved AI request/response to include other metrics in order to provide better insights into performance and potential bottlenecks.

### Improved

- Consolidation of options and settings, to have a single source of truth for configuration and to allow for better overrides and defaults.
- Stream request logging to include execution time metrics for better performance monitoring and debugging insights.
- If the chunk is empty, skip it (keep-alive or heartbeat) when doing chat streams. This prevents unnecessary processing of empty chunks and potential errors when parsing.

### Fixed

- Invalid use of `request` in the `aiChatStream()` BIF, which should have been `chatRequest`.
- Extends for AiTransformRunnable was wrong.
- AiModel extractMessages() was not flattening the messages correctly when the response had multiple choices with multiple messages. Now it properly flattens all messages from all choices into a single array.
- Order of settings merging in `aiChat()` and `aiChatStream()` BIFs was incorrect, causing default options to override user-provided options. Now it merges in the correct order: user options → module settings → default options, allowing for proper overrides.
- Error invoking population in schema builder, the third argument needs to be an array or struct, not a single value.
- Fixed a bug where provider options in the configuration file were not being merged into the request options when creating a service instance.
- Fixed a bug where the `aiService()` BIF was not correctly applying convention-based API key detection when `options.apiKey` was already set but empty. Now it checks if `options.apiKey` is empty before applying the convention key, allowing for proper fallback to environment variables or module settings.

## [2.1.0] - 2026-02-04

What's New: <https://ai.ortusbooks.com/readme/release-history/2.1.0>

### Added

- New event: `onMissingAiProvider` to handle cases where a requested provider is not found.
- `aiModel()` BIF now accepts an additional `options` struct to seed services.
- New configuration: `providers` so you can predefine multiple providers in the module config, with default `params` and `options`.

```js
"providers" : {
	"openai" : {
		"params" : {
			"model" : "gpt-4"
		},
		"options" : {
			"apiKey" : "my-openai-api-key"
		}
	},
	"ollama" : {
		"params" : {
			"model" : "qwen3:0.6b"
		},
		"options" : {
			"baseUrl" : "http://my-ollama-server:11434/"
		}
	}
}
```

- OllamaService now supports custom base URLs for both chat and embeddings endpoints via the `options.baseUrl` parameter.
- `AiBaseRequest.mergeServiceParams()` and `AiBaseRequest.mergeServiceHeaders()` methods now accept an `override` boolean argument to control whether existing values should be overwritten when merging.
- Local Ollama docker setup instructions updated to include the `nomic-embed-text` model for embeddings support.
- Ollama Service now supports embedding generation using the `nomic-embed-text` model.
- **Multi-Tenant Usage Tracking**: Provider-agnostic request tagging for per-tenant billing
  - New `tenantId` option for attributing AI usage to specific tenants
  - New `usageMetadata` option for custom tracking data (cost center, project, userId, etc.)
  - Enhanced `onAITokenCount` events with tenant context for interceptor-based billing
  - Works with all providers: OpenAI, Bedrock, Ollama, DeepSeek, etc.
  - Fully backward compatible - existing code works unchanged
- **Provider-Specific Options Support**: Generic `providerOptions` struct for provider-specific settings
  - New `providerOptions` option for passing provider-specific configuration (e.g., `inferenceProfileArn` for Bedrock)
  - New `getProviderOption(key, defaultValue)` method on requests for retrieving provider options
  - Enables extensibility for any provider-specific features without polluting the common interface
- **OpenSearch Vector Memory Provider**: Full integration with OpenSearch k-NN for semantic search
  - Support for OpenSearch 2.x and 3.x with automatic version detection and space type mapping
  - HNSW index configuration options (M, ef_construction, ef_search parameters)
  - Space type options: cosinesimilarity, l2, innerproduct
  - Basic authentication support (username/password)
  - AWS region configuration for SigV4 authentication with AWS OpenSearch Service
  - Multi-tenant isolation with userId and conversationId filtering
  - Comprehensive test coverage for configuration, validation, and operations
- **OpenAI-Compatible Embedding Support**: Vector memory providers now support custom embedding endpoints
  - New `embeddingOptions` configuration in `BaseVectorMemory` for passing options to embedding provider
  - Use `embeddingOptions.baseURL` for custom OpenAI-compatible embedding service URLs
  - Allows using self-hosted or alternative OpenAI-compatible embedding services
  - Works with providers like Ollama, LM Studio, and other compatible APIs
- **AWS Bedrock Streaming Support**: Full streaming support for Bedrock provider
  - Streaming via `InvokeModelWithResponseStream` API endpoint
  - Support for all model families: Claude, Titan, Llama, Mistral
  - AWS event-stream format parsing with base64 payload decoding
  - OpenAI-compatible streaming response format for consistent callback handling
  - Added more AiError exception handling for service json errors.

### Changed

- All AI provider services now inherit default chat and embedding parameters from the `IAiService` interface, ensuring consistent behavior across providers.
- `IAiService.configure()` method now accepts a generic `options` argument instead of `apiKey`, to better reflect its purpose and support more configuration options.
- `AiRequest` class renamed to `AiChatRequest` for clarity, and multi-modality support.

### Fixed

- Events for chat requests were incorrectly named in the ModuleConfig.bx file. Corrected to `onAIChatRequest`, `onAIChatRequestCreate`, and `onAIChatResponse`.
- `aiChat, aiChatStream` BIF was not passing headers to the AiChatRequest.
- `aiChat, aiChatStream, aiChatAsync` BIF was not using `aiChatRequest()` to build the request, but was building it manually.
- According to the MCP spec prompts should return a key named "arguments" not "args".
- AiRequest was not setting the model correctly from params.
- API key was not being passed to the service in `aiChat(), aiChatStream()` BIF.
- Typo of `chr()` --> `char()` in SSE formatting in MCPRequestProcessor and HTTPTransport.
- `AiModel.getModel()` was not returning the model name correctly when using predefined providers from config.
- Increased Docker Model Runner retry time to 5 seconds with 10 max retries to accommodate large model loading times
- Fixed `url` parameter conflict in OpenSearchVectorMemory by using `requestUrl` for HTTP requests

## [2.0.0] - 2026-01-19

What's New: <https://ai.ortusbooks.com/readme/release-history/2.0.0>

One of our biggest library updates yet! This release introduces a powerful new document loading system, comprehensive security features for MCP servers, and full support for several major AI providers including Mistral, HuggingFace, Groq, OpenRouter, and Ollama. Additionally, we have implemented complete embeddings functionality and made numerous enhancements and fixes across the board.

### Added

- **Document Loaders**: New document loading system for importing content from various sources
  - New `aiDocuments()` BIF for loading documents with automatic type detection
  - New `aiDocumentLoader()` BIF for creating loader instances with advanced configuration
  - New `aiDocumentLoaders()` BIF for retrieving all registered loaders with metadata
  - New `aiMemoryIngest()` BIF for ingesting documents into memory with comprehensive reporting:
    - Single memory or multi-memory fan-out support
    - Async processing for parallel ingestion
    - Automatic chunking with `aiChunk()` integration
    - Token counting with `aiTokens()` integration
    - Cost estimation for embedding operations
    - Detailed ingestion report (documentsIn, chunksOut, stored, skipped, deduped, tokenCount, embeddingCalls, estimatedCost, errors, memorySummary, duration)
  - New `Document` class for standardized document representation with content and metadata
  - New `IDocumentLoader` interface and `BaseDocumentLoader` abstract class for custom loaders
  - **Built-in Loaders**:
    - `TextLoader`: Plain text files (.txt, .text)
    - `MarkdownLoader`: Markdown files with header splitting, code block removal
    - `HTMLLoader`: HTML files and URLs with script/style removal, tag extraction
    - `CSVLoader`: CSV files with row-as-document mode, column filtering
    - `JSONLoader`: JSON files with field extraction, array-as-documents mode
    - `DirectoryLoader`: Batch loading from directories with recursive scanning
  - Fluent API for loader configuration
  - Integration with memory systems via `loadTo()` method and `aiMemoryIngest()` BIF
  - Automatic document chunking support for vector memory
  - Comprehensive documentation in `docs/main-components/document-loaders.md`
- **MCP Server Enterprise Security Features**: Comprehensive security enhancements for MCP servers
  - **CORS Configuration**:
    - `withCors(origins)` - Configure allowed origins (string or array)
    - `addCorsOrigin(origin)` - Add origin dynamically
    - `getCorsAllowedOrigins()` - Get configured origins array
    - `isCorsAllowed(origin)` - Check if origin is allowed with wildcard matching
    - Support for wildcard patterns (`*.example.com`)
    - Support for allowing all origins (`*`)
    - Dynamic `Access-Control-Allow-Origin` header in responses
    - CORS headers included in OPTIONS preflight responses
  - **Request Body Size Limits**:
    - `withBodyLimit(maxBytes)` - Set maximum request body size in bytes
    - `getMaxRequestBodySize()` - Get current limit (0 = unlimited)
    - Returns 413 Payload Too Large error when exceeded
    - Protects against DoS attacks with oversized payloads
  - **Custom API Key Validation**:
    - `withApiKeyProvider(provider)` - Set custom API key validation callback
    - `hasApiKeyProvider()` - Check if provider is configured
    - `verifyApiKey(apiKey, requestData)` - Manual key validation
    - Supports `X-API-Key` header and `Authorization: Bearer` token
    - Provider receives API key and request context for flexible validation
    - Returns 401 Unauthorized for invalid keys
  - **Security Headers**: Automatic inclusion of industry-standard security headers in all responses
    - `X-Content-Type-Options: nosniff`
    - `X-Frame-Options: DENY`
    - `X-XSS-Protection: 1; mode=block`
    - `Referrer-Policy: strict-origin-when-cross-origin`
    - `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`
    - `Strict-Transport-Security: max-age=31536000; includeSubDomains`
    - `Permissions-Policy: geolocation=(), microphone=(), camera=()`
  - **Security Processing Order**: Body size → CORS → Basic Auth → API Key → Request processing
  - Comprehensive documentation in `docs/advanced/mcp-server.md` with examples
  - Security configuration examples in main README.md
  - 9 new integration tests covering all security features
- **Mistral AI Provider Support**: Full integration with Mistral AI services
  - New `MistralService` provider class with OpenAI-compatible API
  - Chat completions with streaming support
  - Embeddings support with `mistral-embed` model
  - Tool/function calling support
  - Default model: `mistral-small-latest`
  - API key detection via `MISTRAL_API_KEY` environment variable
  - Comprehensive integration tests
- **HuggingFace Provider Support**: Full integration with HuggingFace Inference API
  - New `HuggingFaceService` provider class extending BaseService
  - OpenAI-compatible API endpoint at `router.huggingface.co/v1`
  - Default model: `Qwen/Qwen2.5-72B-Instruct`
  - Support for chat completions and embeddings
  - Integration tests for HuggingFace provider
  - API key pattern: `HUGGINGFACE_API_KEY`
- **Groq Provider Support**: Full integration with Groq AI services for fast inference
  - Uses OpenAI-compatible API at `api.groq.com`
  - Default model: `llama-3.3-70b-versatile`
  - Support for chat completions, streaming, and embeddings
  - Environment variable: `GROQ_API_KEY`
- **Embeddings Support**: Complete embeddings functionality for semantic search, clustering, and recommendations
  - New `aiEmbedding()` BIF for generating text embeddings
  - New `AiEmbeddingRequest` class to model embedding requests
  - New `embeddings()` method in `IAiService` interface
  - Support for single text and batch text embedding generation
  - Multiple return formats: raw, embeddings, first
  - **Provider Support**:
    - OpenAI: `text-embedding-3-small` and `text-embedding-3-large` models
    - Ollama: Local embeddings for privacy-sensitive use cases
    - DeepSeek: OpenAI-compatible embeddings API
    - Grok: OpenAI-compatible embeddings API
    - OpenRouter: Aggregated embeddings via multiple models
    - Gemini: Custom implementation with `text-embedding-004` model
  - New embedding-specific events: `onAIEmbeddingRequest`, `onAIEmbeddingResponse`, `beforeAIEmbedding`, `afterAIEmbedding`
  - Comprehensive embeddings documentation in README with examples
  - New `examples/embeddings-example.bx` demonstrating practical use cases
  - Integration tests for embeddings functionality
- ChatMessage now has the following new methods:
  - `format(bindings)` - Formats messages with provided bindings.
  - `render()` - Renders messages using stored bindings.
  - `bind( bindings )` - Binds variables to be used in message formatting.
  - `getBindings(), setBindings( bindings )` - Getters and setters for bindings.
- Detect API Keys by convention in `AIService()` BIF: `<PROVIDER>_API_KEY` from system settings
- **OpenRouter Provider Support**: Full integration with OpenRouter AI services
- Automatic JSON serialization for tool calls that don't return strings
- **Ollama Provider Support**: Complete integration with Ollama for local AI model execution
- **Comprehensive Provider Test Suite**: Individual test files for each AI provider
- **Streaming Support Validation**: Verified aiChatStream() functionality across all providers
- **Docker Compose Testing Infrastructure**: Automated local development and CI/CD support
- **Enhanced GitHub Actions Workflow**: Improved CI/CD pipeline with AI service support
- **BIF Reference Documentation**: Complete function reference table in README
- **Comprehensive Event Documentation**: Complete event system documentation

### Fixed

- If a tool argument doesn't have a description, it would cause an error when generating the schema. Default it to the argument name.
- **Model Name Compatibility**: Updated OllamaService default model from llama3.2 to qwen2.5:0.5b-instruct
- **Docker GPU Support**: Made GPU configuration optional in docker-compose.yml for systems without GPU access
- **Test Model References**: Corrected model names in Ollama tests to match available models

## [1.2.0] - 2025-06-19

### Added

- New gradle wrapper and build system
- New `Tool.getArgumentsSchema()` method to retrieve the arguments schema for use by any provider.
- New logging params for console debugging: `logRequestToConsole`, `logResponseToConsole`
- Tool support for Claude LLMs
- Tool message for open ai tools when no local tools are available.
- New `ChatMessage` helper method: `getNonSystemMessages()` to retrieve all messages except the system message.
- `ChatRequest` now has the original `ChatMessage` as a property, so you can access the original message in the request.
- Latest Claude Sonnet model support: `claude-sonnet-4-0` as its default.
- Streamline of env on tests
- Added to the config the following options: `logRequest`, `logResponse`, `timeout`, `returnFormat`, so you can control the behavior of the services globally.
- Some compatibilities so it can be used in CFML apps.
- Ability for AI responses to be influenced by the `onAIResponse` event.

### Fixed

- Version pinned to `1.0.0` in the `box.json` file by accident.

## [1.1.0] - 2025-05-17

### Added

- Claude LLM Support
- Ability for the services to pre-seed params into chat requests
- Ability for the services to pre-seed headers into chat requests
- Error logging for the services

### Fixed

- Custom headers could not be added due to closure encapsulation

## [1.0.1] - 2025-03-21

### Fixed

- Missing the `settings` in the module config.
- Invalid name for the module config.

## [1.0.0] - 2025-03-17

- First iteration of this module

[unreleased]: https://github.com/ortus-boxlang/bx-ai/compare/v3.8.0...HEAD
[3.8.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.7.0...v3.8.0
[3.7.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.6.0...v3.7.0
[3.6.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.5.0...v3.6.0
[3.5.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.4.0...v3.5.0
[3.4.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.3.2...v3.4.0
[3.3.2]: https://github.com/ortus-boxlang/bx-ai/compare/v3.3.1...v3.3.2
[3.3.1]: https://github.com/ortus-boxlang/bx-ai/compare/v3.3.0...v3.3.1
[3.3.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.2.0...v3.3.0
[3.2.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.1.0...v3.2.0
[3.1.0]: https://github.com/ortus-boxlang/bx-ai/compare/v3.0.0...v3.1.0
[3.0.0]: https://github.com/ortus-boxlang/bx-ai/compare/v2.4.0...v3.0.0
[2.4.0]: https://github.com/ortus-boxlang/bx-ai/compare/v2.3.0...v2.4.0
[2.3.0]: https://github.com/ortus-boxlang/bx-ai/compare/v2.2.0...v2.3.0
[2.2.0]: https://github.com/ortus-boxlang/bx-ai/compare/v2.1.0...v2.2.0
[2.1.0]: https://github.com/ortus-boxlang/bx-ai/compare/v2.0.0...v2.1.0
[2.0.0]: https://github.com/ortus-boxlang/bx-ai/compare/v1.2.0...v2.0.0
[1.2.0]: https://github.com/ortus-boxlang/bx-ai/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/ortus-boxlang/bx-ai/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/ortus-boxlang/bx-ai/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/ortus-boxlang/bx-ai/compare/75d7de99df83fbf553920bec4c601f825506820a...v1.0.0
