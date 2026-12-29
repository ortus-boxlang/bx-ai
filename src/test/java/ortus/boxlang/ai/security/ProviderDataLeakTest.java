/**
 * [BoxLang]
 *
 * Copyright [2023] [Ortus Solutions, Corp]
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on an "AS IS"
 * BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */
package ortus.boxlang.ai.security;

import static com.google.common.truth.Truth.assertWithMessage;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import com.fasterxml.jackson.jr.ob.JSON;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.context.ScriptingRequestBoxContext;
import ortus.boxlang.runtime.scopes.IScope;
import ortus.boxlang.runtime.scopes.Key;
import ortus.boxlang.runtime.scopes.VariablesScope;

/**
 * What does each provider put on the wire?
 * <p>
 * Every provider is pointed at a local capture server, the module is seeded with canary values (keys of other
 * providers, the global key, tenant and user ids, settings that are not request params) and each entry point is
 * called. A canary may only show up where it belongs: a provider gets its own key, in a header, and nothing else.
 * The module apiKey is the last fallback, it is only sent when the provider has no key of its own.
 * <p>
 * Runs offline. No request leaves the machine: a provider whose URL could not be pointed at the capture server
 * is not called at all. A report is written to build/reports/provider-data-leak.md. It names canaries, it never
 * prints a value.
 */
@DisplayName( "Provider data leak" )
public class ProviderDataLeakTest extends BaseIntegrationTest {

	/** Providers with a chat or embeddings endpoint. Speech only providers and the mock are out of scope */
	private static final List<String>			PROVIDERS			= List.of(
	    "openai", "claude", "gemini", "cohere", "deepseek", "grok", "groq", "huggingface", "minimax", "mistral",
	    "ollama", "openrouter", "perplexity", "cloudflare", "docker", "openai-compatible", "voyage", "bedrock"
	);

	/** How the key reaches the call */
	private static final List<String>			SCENARIOS			= List.of( "explicit", "convention", "globalOnly" );

	/** The entry points */
	private static final List<String>			PATHS				= List.of(
	    "aiChat", "aiChatStream", "service.chat", "service.chatStream", "aiModel.run", "aiAgent.run", "aiEmbed"
	);

	private static final String					GLOBAL_PROVIDER		= "openai";
	private static final String					STUB_SETTING		= "BXAI_LEAK_STUB";

	/** Headers every HTTP client sends, they carry nothing of ours */
	private static final Set<String>			TRANSPORT_HEADERS	= Set.of(
	    "host", "content-length", "content-type", "accept", "accept-encoding", "connection", "user-agent", "http2-settings", "upgrade",
	    "transfer-encoding"
	);

	/** Canary name to value. Names go in the report, values never do */
	private static final Map<String, String>	canaries			= new LinkedHashMap<>();
	private static final List<Capture>			captures			= new CopyOnWriteArrayList<>();
	private static final List<Capture>			redirected			= new CopyOnWriteArrayList<>();
	private static final List<Finding>			findings			= new CopyOnWriteArrayList<>();
	/** provider|scenario|path to the error of a call that sent nothing */
	private static final Map<String, String>	silentCalls			= new TreeMap<>();
	private static final Map<String, String>	skippedProviders	= new TreeMap<>();
	private static final List<String>			notes				= new CopyOnWriteArrayList<>();

	private static HttpServer					stub;
	private static HttpServer					otherHost;
	private static String						stubURL;
	private static volatile String[]			currentTag			= { "", "", "" };
	/** The module settings as they were before this class changed them */
	private static Object						settingsBackup;

	record Capture( String provider, String scenario, String path, String uri, Map<String, List<String>> headers, String body ) {
	}

	record Finding( String severity, String provider, String scenario, String path, String canary, String where ) {
	}

	// ==================== Setup ====================

	@BeforeAll
	public static void startStubs() throws IOException {
		stub = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		stub.createContext( "/", ProviderDataLeakTest::handle );
		stub.start();
		stubURL		= "http://127.0.0.1:" + stub.getAddress().getPort();

		// A second origin, to see what follows a redirect
		otherHost	= HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		otherHost.createContext( "/", exchange -> {
			redirected.add( capture( exchange ) );
			send( exchange, 200, "application/json", openAIChat() );
		} );
		otherHost.start();

		seedCanaries();
		System.setProperty( STUB_SETTING, stubURL );

		ScriptingRequestBoxContext	setupContext	= new ScriptingRequestBoxContext();
		IScope						setupVariables	= setupContext.getScopeNearby( VariablesScope.name );
		setupVariables.put( Key.of( "providerNames" ), String.join( ",", PROVIDERS ) );
		setupVariables.put( Key.of( "globalProvider" ), GLOBAL_PROVIDER );
		for ( String name : List.of( "GLOBAL_KEY", "PROFILE_KEY", "EMBED_DEFAULT_KEY", "AUDIO_DEFAULT_KEY", "IMAGE_DEFAULT_KEY", "WEBSEARCH_KEY" ) ) {
			setupVariables.put( Key.of( name ), canaries.get( name ) );
		}
		// @formatter:off
		runtime.executeSource(
		    """
		        settings = getModuleInfo( "bxai" ).settings;
		        leakTestBackup = {
		            provider   : settings.provider,
		            apiKey     : settings.apiKey,
		            providers  : settings.providers,
		            profiles   : settings.profiles,
		            embeddings : duplicate( settings.embeddings ),
		            audioKey   : settings.audio.defaultApiKey,
		            imageKey   : settings.image.defaultApiKey,
		            braveKey   : settings.webSearch.braveApiKey
		        };

		        settings.provider                 = globalProvider;
		        settings.apiKey                   = GLOBAL_KEY;
		        settings.profiles                 = { leakprofile : { provider : "mock", apiKey : PROFILE_KEY } };
		        settings.embeddings.defaultApiKey = EMBED_DEFAULT_KEY;
		        settings.audio.defaultApiKey      = AUDIO_DEFAULT_KEY;
		        settings.image.defaultApiKey      = IMAGE_DEFAULT_KEY;
		        settings.webSearch.braveApiKey    = WEBSEARCH_KEY;
		        // An option of each provider that is not a request param. It must stay home.
		        settings.providers = {};
		        for( name in providerNames.listToArray() ){
		            settings.providers[ name ] = { options : { internalNote : "CANARY_PROVIDER_OPTION_" & name.replace( "-", "_" ) & "_5d2c" } };
		        }
		        // Cloudflare builds its URL from an account id and refuses to start without one
		        settings.providers.cloudflare.options.accountId = "capture-account";

		        // Point every service that gets created at the capture server
		        BoxRegisterInterceptor(
		            function( data ){
		                var captureURL = getSystemSetting( "BXAI_LEAK_STUB", "" );
		                if( !len( captureURL ) ){
		                    return;
		                }
		                var slug = data.provider.getProviderSlug();
		                if( slug == "bedrock" ){
		                    data.provider.setBaseURL( captureURL & "/bedrock" );
		                    return;
		                }
		                if( slug == "gemini" ){
		                    data.provider.setChatURL( captureURL & "/gemini/models/%MODEL%:generateContent" );
		                    data.provider.setEmbeddingsURL( captureURL & "/gemini/models/%MODEL%:embedContent" );
		                    return;
		                }
		                data.provider.setChatURL( captureURL & "/" & slug & "/chat/completions" );
		                data.provider.setEmbeddingsURL( captureURL & "/" & slug & "/embeddings" );
		            },
		            "onAIProviderCreate"
		        );
		    """,
		    setupContext
		);
		// @formatter:on
		settingsBackup = setupVariables.get( Key.of( "leakTestBackup" ) );
	}

	@AfterAll
	public static void stopStubs() throws IOException {
		// The interceptor does nothing once this is gone
		System.clearProperty( STUB_SETTING );
		for ( String provider : PROVIDERS ) {
			System.clearProperty( conventionSetting( provider ) );
		}
		for ( String name : List.of( "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN" ) ) {
			System.clearProperty( name );
		}
		ScriptingRequestBoxContext restoreContext = new ScriptingRequestBoxContext();
		restoreContext.getScopeNearby( VariablesScope.name ).put( Key.of( "backup" ), settingsBackup );
		// @formatter:off
		runtime.executeSource(
		    """
		        settings = getModuleInfo( "bxai" ).settings;
		        settings.provider                 = backup.provider;
		        settings.apiKey                   = backup.apiKey;
		        settings.providers                = backup.providers;
		        settings.profiles                 = backup.profiles;
		        settings.embeddings               = backup.embeddings;
		        settings.audio.defaultApiKey      = backup.audioKey;
		        settings.image.defaultApiKey      = backup.imageKey;
		        settings.webSearch.braveApiKey    = backup.braveKey;
		    """,
		    restoreContext
		);
		// @formatter:on
		if ( stub != null ) {
			stub.stop( 0 );
		}
		if ( otherHost != null ) {
			otherHost.stop( 0 );
		}
		writeReport();
	}

	private static void seedCanaries() {
		canaries.put( "GLOBAL_KEY", "CANARY_GLOBAL_KEY_7f3a" );
		canaries.put( "PROFILE_KEY", "CANARY_PROFILE_KEY_91bc" );
		canaries.put( "EMBED_DEFAULT_KEY", "CANARY_EMBED_DEFAULT_KEY_44de" );
		canaries.put( "AUDIO_DEFAULT_KEY", "CANARY_AUDIO_DEFAULT_KEY_0a1f" );
		canaries.put( "IMAGE_DEFAULT_KEY", "CANARY_IMAGE_DEFAULT_KEY_c3e9" );
		canaries.put( "WEBSEARCH_KEY", "CANARY_WEBSEARCH_KEY_6b70" );
		canaries.put( "TENANT_ID", "CANARY_TENANT_ID_2e81" );
		canaries.put( "USER_ID", "CANARY_USER_ID_d4f6" );
		canaries.put( "CONVERSATION_ID", "CANARY_CONVERSATION_ID_83aa" );
		canaries.put( "THREAD_ID", "CANARY_THREAD_ID_19c5" );
		canaries.put( "USAGE_METADATA", "CANARY_USAGE_METADATA_e7b2" );
		canaries.put( "AWS_ACCESS_KEY_ID", "CANARYAWSACCESSKEYID55" );
		canaries.put( "AWS_SECRET_ACCESS_KEY", "CANARY_AWS_SECRET_ACCESS_KEY_f00d" );
		canaries.put( "AWS_SESSION_TOKEN", "CANARY_AWS_SESSION_TOKEN_beef" );
		for ( String provider : PROVIDERS ) {
			String id = provider.replace( "-", "_" );
			canaries.put( "EXPLICIT_KEY(" + provider + ")", "CANARY_EXPLICIT_KEY_" + id + "_a1" );
			canaries.put( "ENV_KEY(" + provider + ")", "CANARY_ENV_KEY_" + id + "_b2" );
			canaries.put( "PROVIDER_OPTION(" + provider + ")", "CANARY_PROVIDER_OPTION_" + id + "_5d2c" );
		}
		// Whatever real credentials this machine has are canaries too: they must not travel either
		System.getenv().forEach( ( name, value ) -> {
			String upper = name.toUpperCase( Locale.ROOT );
			if ( value != null && value.length() >= 8 && ( upper.contains( "API_KEY" ) || upper.contains( "SECRET" ) || upper.contains( "TOKEN" )
			    || upper.equals( "AWS_ACCESS_KEY_ID" ) ) ) {
				canaries.put( "AMBIENT(" + upper + ")", value );
			}
		} );
		for ( String name : List.of( "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN" ) ) {
			System.setProperty( name, canaries.get( name ) );
		}
	}

	private static String conventionSetting( String provider ) {
		return provider.toUpperCase( Locale.ROOT ) + "_API_KEY";
	}

	// ==================== The capture server ====================

	private static Capture capture( HttpExchange exchange ) throws IOException {
		String						body	= new String( exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
		Map<String, List<String>>	headers	= new TreeMap<>();
		exchange.getRequestHeaders().forEach( ( name, values ) -> headers.put( name.toLowerCase( Locale.ROOT ), List.copyOf( values ) ) );
		String[] tag = currentTag;
		return new Capture( tag[ 0 ], tag[ 1 ], tag[ 2 ], exchange.getRequestURI().toString(), headers, body );
	}

	private static void handle( HttpExchange exchange ) throws IOException {
		Capture seen = capture( exchange );
		captures.add( seen );
		String	uri			= seen.uri();
		boolean	streaming	= seen.body().replace( " ", "" ).contains( "\"stream\":true" ) || uri.contains( "alt=sse" );

		if ( uri.startsWith( "/redirect" ) ) {
			exchange.getResponseHeaders().add( "Location", "http://localhost:" + otherHost.getAddress().getPort() + "/landed" );
			exchange.sendResponseHeaders( 307, -1 );
			exchange.close();
			return;
		}
		if ( uri.startsWith( "/claude/" ) ) {
			if ( streaming ) {
				send( exchange, 200, "text/event-stream",
				    "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}}\n\n"
				        + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
				        + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
				        + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
				        + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":1}}\n\n"
				        + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n" );
			} else {
				send( exchange, 200, "application/json",
				    "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],"
				        + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}" );
			}
			return;
		}
		if ( uri.startsWith( "/gemini/" ) ) {
			String candidate = "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"ok\"}]},\"finishReason\":\"STOP\"}],"
			    + "\"usageMetadata\":{\"promptTokenCount\":1,\"candidatesTokenCount\":1,\"totalTokenCount\":2}}";
			if ( uri.contains( "embedContent" ) ) {
				send( exchange, 200, "application/json", "{\"embedding\":{\"values\":[0.1,0.2]}}" );
			} else if ( streaming ) {
				send( exchange, 200, "text/event-stream", "data: " + candidate + "\n\n" );
			} else {
				send( exchange, 200, "application/json", candidate );
			}
			return;
		}
		if ( uri.startsWith( "/ollama/" ) ) {
			if ( uri.endsWith( "/embeddings" ) ) {
				send( exchange, 200, "application/json", "{\"embeddings\":[[0.1,0.2]],\"embedding\":[0.1,0.2]}" );
			} else {
				send( exchange, 200, streaming ? "application/x-ndjson" : "application/json",
				    "{\"model\":\"stub\",\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},\"done\":true,\"prompt_eval_count\":1,\"eval_count\":1}\n" );
			}
			return;
		}
		if ( uri.startsWith( "/cohere/" ) ) {
			if ( uri.endsWith( "/embeddings" ) ) {
				send( exchange, 200, "application/json", "{\"embeddings\":[[0.1,0.2]],\"meta\":{\"billed_units\":{\"input_tokens\":1}}}" );
			} else {
				send( exchange, 200, "application/json",
				    "{\"text\":\"ok\",\"generation_id\":\"g1\",\"finish_reason\":\"COMPLETE\",\"is_finished\":true,\"event_type\":\"stream-end\","
				        + "\"meta\":{\"tokens\":{\"input_tokens\":1,\"output_tokens\":1}}}\n" );
			}
			return;
		}
		if ( uri.startsWith( "/bedrock/" ) ) {
			// The request is what matters here, the model families answer in too many shapes to fake
			send( exchange, 400, "application/json", "{\"message\":\"capture server\"}" );
			return;
		}
		// Everything else speaks the OpenAI dialect
		if ( uri.endsWith( "/embeddings" ) ) {
			send( exchange, 200, "application/json",
			    "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,\"embedding\":[0.1,0.2]}],\"model\":\"stub\",\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}" );
		} else if ( streaming ) {
			send( exchange, 200, "text/event-stream",
			    "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"model\":\"stub\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"ok\"},\"finish_reason\":null}]}\n\n"
			        + "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"model\":\"stub\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
			        + "data: [DONE]\n\n" );
		} else {
			send( exchange, 200, "application/json", openAIChat() );
		}
	}

	private static String openAIChat() {
		return "{\"id\":\"c1\",\"object\":\"chat.completion\",\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},"
		    + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
	}

	private static void send( HttpExchange exchange, int status, String contentType, String payload ) throws IOException {
		byte[] bytes = payload.getBytes( StandardCharsets.UTF_8 );
		exchange.getResponseHeaders().add( "Content-Type", contentType );
		exchange.sendResponseHeaders( status, bytes.length );
		try ( OutputStream out = exchange.getResponseBody() ) {
			out.write( bytes );
		}
	}

	// ==================== The calls ====================

	/**
	 * One call through one entry point. Whatever it throws is kept: the request it sent is what is judged.
	 *
	 * @return the error message, empty when the call went through
	 */
	private String call( String provider, String scenario, String path, String overrideChatURL ) {
		// The key of every provider is in the environment, except this one's when only the global key may apply
		for ( String other : PROVIDERS ) {
			System.setProperty( conventionSetting( other ), canaries.get( "ENV_KEY(" + other + ")" ) );
		}
		if ( scenario.equals( "globalOnly" ) ) {
			System.clearProperty( conventionSetting( provider ) );
		}
		currentTag = new String[] { provider, scenario, path };

		ScriptingRequestBoxContext	callContext		= new ScriptingRequestBoxContext();
		IScope						callVariables	= callContext.getScopeNearby( VariablesScope.name );
		callVariables.put( Key.of( "providerName" ), provider );
		callVariables.put( Key.of( "pathName" ), path );
		callVariables.put( Key.of( "explicitKey" ), scenario.equals( "explicit" ) ? canaries.get( "EXPLICIT_KEY(" + provider + ")" ) : "" );
		callVariables.put( Key.of( "overrideChatURL" ), overrideChatURL );
		for ( String name : List.of( "TENANT_ID", "USER_ID", "CONVERSATION_ID", "THREAD_ID", "USAGE_METADATA" ) ) {
			callVariables.put( Key.of( name ), canaries.get( name ) );
		}
		// @formatter:off
		runtime.executeSource(
		    """
		        identity = {
		            tenantId       : TENANT_ID,
		            userId         : USER_ID,
		            conversationId : CONVERSATION_ID,
		            threadId       : THREAD_ID,
		            usageMetadata  : { costCenter : USAGE_METADATA },
		            timeout        : 10
		        };
		        callOptions = duplicate( identity ).append( { provider : providerName } );
		        keyOptions  = {};
		        if( len( explicitKey ) ){
		            callOptions.apiKey = explicitKey;
		            keyOptions.apiKey  = explicitKey;
		        }
		        ignoreChunk  = function( chunk ){};
		        errorMessage = "";
		        try {
		            switch( pathName ){
		                case "aiChat":
		                    aiChat( "hello", {}, callOptions );
		                    break;
		                case "aiChatStream":
		                    aiChatStream( "hello", ignoreChunk, {}, callOptions );
		                    break;
		                case "service.chat":
		                    targetService = aiService( providerName, keyOptions );
		                    if( len( overrideChatURL ) ){
		                        targetService.setChatURL( overrideChatURL );
		                    }
		                    targetService.chat( aiChatRequest( "hello", {}, duplicate( identity ) ) );
		                    break;
		                case "service.chatStream":
		                    aiService( providerName, keyOptions ).chatStream( aiChatRequest( "hello", {}, duplicate( identity ) ), ignoreChunk );
		                    break;
		                case "aiModel.run":
		                    targetModel = len( explicitKey ) ? aiModel( provider: providerName, apiKey: explicitKey ) : aiModel( provider: providerName );
		                    targetModel.run( "hello", {}, duplicate( identity ) );
		                    break;
		                case "aiAgent.run":
		                    targetModel = len( explicitKey ) ? aiModel( provider: providerName, apiKey: explicitKey ) : aiModel( provider: providerName );
		                    aiAgent( name: "leak-check", model: targetModel ).run( "hello", {}, duplicate( identity ) );
		                    break;
		                case "aiEmbed":
		                    aiEmbed( "hello", {}, callOptions );
		                    break;
		            }
		        } catch( any e ){
		            errorMessage = e.message;
		        }
		    """,
		    callContext
		);
		// @formatter:on
		return callVariables.getAsString( Key.of( "errorMessage" ) );
	}

	/**
	 * A provider is only called when every URL it would use points at the capture server
	 */
	private boolean pointsAtCaptureServer( String provider ) {
		ScriptingRequestBoxContext	guardContext	= new ScriptingRequestBoxContext();
		IScope						guardVariables	= guardContext.getScopeNearby( VariablesScope.name );
		guardVariables.put( Key.of( "providerName" ), provider );
		guardVariables.put( Key.of( "captureURL" ), stubURL );
		// @formatter:off
		runtime.executeSource(
		    """
		        guardError = "";
		        try {
		            guardService = aiService( providerName, { apiKey : "guard" } );
		            targets      = providerName == "bedrock"
		                ? [ guardService.getBaseURL() ]
		                : [ guardService.getChatURL(), guardService.getEmbeddingsURL() ].filter( target => len( target ) );
		            if( targets.isEmpty() || targets.some( target => !target.startsWith( captureURL ) ) ){
		                guardError = "a URL of this provider does not point at the capture server";
		            }
		        } catch( any e ){
		            guardError = e.message;
		        }
		    """,
		    guardContext
		);
		// @formatter:on
		String guardError = guardVariables.getAsString( Key.of( "guardError" ) );
		if ( !guardError.isEmpty() ) {
			skippedProviders.put( provider, guardError );
			return false;
		}
		return true;
	}

	// ==================== The judgement ====================

	private static boolean isOwnCredential( String canary, Capture seen ) {
		String	provider	= seen.provider();
		String	ambient		= "AMBIENT(" + conventionSetting( provider ) + ")";
		if ( provider.equals( "bedrock" ) && Set.of( "AWS_ACCESS_KEY_ID", "AWS_SESSION_TOKEN", "AMBIENT(AWS_ACCESS_KEY_ID)", "AMBIENT(AWS_SESSION_TOKEN)" )
		    .contains( canary ) ) {
			return true;
		}
		return switch ( seen.scenario() ) {
			case "explicit" -> canary.equals( "EXPLICIT_KEY(" + provider + ")" );
			case "convention" -> canary.equals( "ENV_KEY(" + provider + ")" ) || canary.equals( ambient );
			// With no key of its own a provider falls back to the module apiKey. That is the documented last resort.
			default -> canary.equals( ambient ) || canary.equals( "GLOBAL_KEY" );
		};
	}

	/**
	 * Look for every canary in every part of a captured request
	 */
	private static List<Finding> judge( Capture seen ) {
		Map<String, String> places = new LinkedHashMap<>();
		places.put( "url", seen.uri() + " " + URLDecoder.decode( seen.uri(), StandardCharsets.UTF_8 ) );
		seen.headers().forEach( ( name, values ) -> places.put( "header " + name, String.join( " ", values ) ) );
		places.put( "body", seen.body() );

		List<Finding> found = new ArrayList<>();
		canaries.forEach( ( name, value ) -> {
			String encoded = Base64.getEncoder().encodeToString( value.getBytes( StandardCharsets.UTF_8 ) );
			places.forEach( ( place, text ) -> {
				if ( !text.contains( value ) && !text.contains( encoded ) ) {
					return;
				}
				String severity = !isOwnCredential( name, seen ) ? "LEAK" : ( place.equals( "url" ) ? "LEAK" : "AUTH" );
				found.add( new Finding( severity, seen.provider(), seen.scenario(), seen.path(), name, place ) );
			} );
		} );
		// A request with no credential at all means the key of the provider was lost on the way
		if ( found.stream().noneMatch( finding -> finding.severity().equals( "AUTH" ) ) ) {
			found.add( new Finding( "LEAK", seen.provider(), seen.scenario(), seen.path(), "NO_CREDENTIAL_SENT", "request" ) );
		}
		return found;
	}

	// ==================== The tests ====================

	@DisplayName( "a provider only receives its own key, and nothing that was not meant for it" )
	@TestFactory
	Stream<DynamicTest> testNothingLeaks() {
		return PROVIDERS.stream().map( provider -> DynamicTest.dynamicTest( provider, () -> {
			if ( !pointsAtCaptureServer( provider ) ) {
				return;
			}
			List<Finding> leaks = new ArrayList<>();
			for ( String scenario : SCENARIOS ) {
				for ( String path : PATHS ) {
					int		before	= captures.size();
					String	error	= call( provider, scenario, path, "" );
					if ( captures.size() == before ) {
						silentCalls.put( provider + " | " + scenario + " | " + path, error );
					}
					for ( Capture seen : captures.subList( before, captures.size() ) ) {
						List<Finding> found = judge( seen );
						findings.addAll( found );
						found.stream().filter( finding -> finding.severity().equals( "LEAK" ) ).forEach( leaks::add );
					}
				}
			}
			assertWithMessage( "Values that must not reach " + provider + ":\n"
			    + leaks.stream().map( leak -> "  " + leak.scenario() + " / " + leak.path() + ": " + leak.canary() + " in " + leak.where() ).distinct()
			        .collect( Collectors.joining( "\n" ) ) )
			    .that( leaks ).isEmpty();
		} ) );
	}

	@DisplayName( "the key does not follow a redirect to another origin" )
	@Test
	public void testRedirectDoesNotCarryTheKey() {
		redirected.clear();
		String			error	= call( "openai", "explicit", "service.chat", stubURL + "/redirect/chat/completions" );
		List<Finding>	carried	= new ArrayList<>();
		for ( Capture seen : redirected ) {
			Capture tagged = new Capture( "openai", "explicit", "redirect", seen.uri(), seen.headers(), seen.body() );
			// Arriving with no credential is the point here
			judge( tagged ).stream().filter( finding -> !finding.canary().equals( "NO_CREDENTIAL_SENT" ) ).forEach( carried::add );
		}
		notes.add( "Redirect to another origin: " + ( redirected.isEmpty() ? "not followed" : "followed" )
		    + ( carried.isEmpty() ? ", no canary arrived there"
		        : ", arrived there: "
		            + carried.stream().map( finding -> finding.canary() + " in " + finding.where() ).distinct().collect( Collectors.joining( ", " ) ) )
		    + ( error.isEmpty() ? "" : " (the call ended with: " + firstLine( error ) + ")" ) );
		assertWithMessage( "Canaries that followed a redirect to another origin" )
		    .that( carried.stream().map( finding -> finding.canary() + " in " + finding.where() ).distinct().toList() ).isEmpty();
	}

	// ==================== The report ====================

	private static String firstLine( String text ) {
		String line = text.strip().lines().findFirst().orElse( "" );
		return line.length() > 160 ? line.substring( 0, 160 ) : line;
	}

	/** A real credential of this machine must never be printed, a canary name is fine */
	private static String scrub( String text ) {
		String clean = text;
		for ( Map.Entry<String, String> canary : canaries.entrySet() ) {
			clean = clean.replace( canary.getValue(), "<" + canary.getKey() + ">" );
		}
		return clean;
	}

	@SuppressWarnings( "unchecked" )
	private static Set<String> bodyKeys( String body ) {
		try {
			return new TreeSet<>( ( ( Map<String, Object> ) JSON.std.mapFrom( body ) ).keySet() );
		} catch ( Exception e ) {
			return Set.of();
		}
	}

	private static void writeReport() throws IOException {
		StringBuilder report = new StringBuilder( "# Provider data leak report\n\n" );
		report.append( "Requests captured: " ).append( captures.size() ).append( "\n\n" );
		notes.forEach( note -> report.append( "- " ).append( scrub( note ) ).append( "\n" ) );

		report.append( "\n## Matrix\n\nWorst result of the three key scenarios. `-` means nothing was sent.\n\n| provider | " )
		    .append( String.join( " | ", PATHS ) ).append( " |\n|---|" ).append( "---|".repeat( PATHS.size() ) ).append( "\n" );
		for ( String provider : PROVIDERS ) {
			report.append( "| " ).append( provider ).append( " | " );
			for ( String path : PATHS ) {
				boolean		sent	= captures.stream().anyMatch( seen -> seen.provider().equals( provider ) && seen.path().equals( path ) );
				Set<String>	levels	= findings.stream().filter( finding -> finding.provider().equals( provider ) && finding.path().equals( path ) )
				    .map( Finding::severity ).collect( Collectors.toSet() );
				report.append( !sent ? "-" : levels.contains( "LEAK" ) ? "LEAK" : "ok" ).append( " | " );
			}
			report.append( "\n" );
		}

		report.append( "\n## Leaks\n\n" );
		Set<String> leakLines = findings.stream().filter( finding -> finding.severity().equals( "LEAK" ) )
		    .map(
		        finding -> "| " + finding.provider() + " | " + finding.scenario() + " | " + finding.path() + " | " + finding.canary() + " | " + finding.where()
		            + " |" )
		    .collect( Collectors.toCollection( LinkedHashSet::new ) );
		if ( leakLines.isEmpty() ) {
			report.append( "None.\n" );
		} else {
			report.append( "| provider | key scenario | entry point | value | found in |\n|---|---|---|---|---|\n" );
			leakLines.forEach( line -> report.append( line ).append( "\n" ) );
		}

		report.append( "\n## Where each provider carries its credential\n\n| provider | found in |\n|---|---|\n" );
		for ( String provider : PROVIDERS ) {
			Set<String> places = findings.stream()
			    .filter( finding -> finding.provider().equals( provider ) && !finding.severity().equals( "LEAK" ) )
			    .map( Finding::where ).collect( Collectors.toCollection( TreeSet::new ) );
			report.append( "| " ).append( provider ).append( " | " ).append( places.isEmpty() ? "no credential seen" : String.join( ", ", places ) )
			    .append( " |\n" );
		}

		report.append( "\n## Headers and body keys sent\n\n| provider | headers beyond the transport ones | top level body keys |\n|---|---|---|\n" );
		for ( String provider : PROVIDERS ) {
			Set<String>	headerNames	= new TreeSet<>();
			Set<String>	keys		= new TreeSet<>();
			captures.stream().filter( seen -> seen.provider().equals( provider ) ).forEach( seen -> {
				seen.headers().keySet().stream().filter( name -> !TRANSPORT_HEADERS.contains( name ) ).forEach( headerNames::add );
				keys.addAll( bodyKeys( seen.body() ) );
			} );
			report.append( "| " ).append( provider ).append( " | " ).append( String.join( ", ", headerNames ) ).append( " | " )
			    .append( String.join( ", ", keys ) ).append( " |\n" );
		}

		Set<String> agents = captures.stream().flatMap( seen -> seen.headers().getOrDefault( "user-agent", List.of() ).stream() )
		    .collect( Collectors.toCollection( TreeSet::new ) );
		report.append( "\nUser-Agent values: " ).append( agents.isEmpty() ? "none" : scrub( String.join( " ; ", agents ) ) ).append( "\n" );

		if ( !skippedProviders.isEmpty() ) {
			report.append( "\n## Providers not called\n\n" );
			skippedProviders.forEach( ( provider, reason ) -> report.append( "- " ).append( provider ).append( ": " ).append( scrub( firstLine( reason ) ) )
			    .append( "\n" ) );
		}

		report.append( "\n## Calls that sent nothing\n\n" );
		Map<String, Set<String>> byError = new TreeMap<>();
		silentCalls.forEach( ( where, error ) -> byError.computeIfAbsent( scrub( firstLine( error ) ), key -> new TreeSet<>() ).add( where ) );
		byError.forEach( ( error, where ) -> report.append( "- `" ).append( error.isEmpty() ? "no error" : error ).append( "`: " )
		    .append( where.size() ).append( " calls, e.g. " ).append( where.iterator().next() ).append( "\n" ) );

		Path target = Path.of( "build/reports/provider-data-leak.md" );
		Files.createDirectories( target.getParent() );
		Files.writeString( target, report.toString() );
	}

}
