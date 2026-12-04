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
package ortus.boxlang.ai.tools;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.jr.ob.JSON;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * ClosureTool hands the closure the originating chat request as `_chatRequest`. It used to put it in the very struct
 * of arguments the provider keeps in the conversation, so the next request of the tool loop sent the whole internal
 * request back to the model: API key, headers, history and tools. That struct is the `input` of the `tool_use` block
 * for Claude and for Claude models on Bedrock (whose request carried the AWS credentials), and the `call` repeated in
 * Cohere's `tool_results`. OpenAI-shaped providers parse a fresh struct from the arguments string, so they never leaked;
 * they are covered here to keep it that way.
 * <p>
 * Runs offline against local stubs of each API: the first call answers with a tool call, the second (the one carrying
 * the tool result) with text.
 */
@DisplayName( "ClosureTool arguments" )
public class ClosureToolArgsTest extends BaseIntegrationTest {

	private static final String		API_KEY		= "stub-secret-key-1234";
	private static HttpServer		stub;
	private static String			stubURL;
	private static String			stubBase;
	private static final String		AWS_SECRET	= "stub-aws-secret-5678";
	/** Every raw request body the stub received, in order */
	private static List<String>		rawBodies	= new CopyOnWriteArrayList<>();
	/** The `input` of the tool_use block to answer with */
	private static volatile String	toolInput	= "{\"city\":\"Madrid\"}";

	@BeforeAll
	public static void startStub() throws IOException {
		stub = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		stub.createContext( "/v1/messages", ClosureToolArgsTest::handleMessages );
		// Bedrock's InvokeModel for Claude models takes the same Messages API body
		stub.createContext( "/model/", ClosureToolArgsTest::handleMessages );
		stub.createContext( "/v1/chat/completions", ClosureToolArgsTest::handleOpenAI );
		stub.createContext( "/v1/chat", ClosureToolArgsTest::handleCohere );
		stub.start();
		stubBase	= "http://127.0.0.1:" + stub.getAddress().getPort();
		stubURL		= stubBase + "/v1/messages";
	}

	@AfterAll
	public static void stopStub() {
		if ( stub != null ) {
			stub.stop( 0 );
		}
	}

	private static void handleMessages( HttpExchange exchange ) throws IOException {
		String raw = new String( exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
		rawBodies.add( raw );
		Map<String, Object>	body		= JSON.std.mapFrom( raw );
		boolean				stream		= Boolean.TRUE.equals( body.get( "stream" ) );
		boolean				toolDone	= raw.contains( "\"tool_result\"" );

		if ( !stream ) {
			send( exchange, "application/json", toolDone
			    ? "{\"id\":\"msg_2\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[{\"type\":\"text\",\"text\":\"done\"}],"
			        + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}"
			    : "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[{\"type\":\"tool_use\",\"id\":\"toolu_1\","
			        + "\"name\":\"get_weather\",\"input\":" + toolInput
			        + "}],\"stop_reason\":\"tool_use\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}" );
			return;
		}

		String	start	= "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}}\n\n";
		String	stop	= "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
		if ( toolDone ) {
			send( exchange, "text/event-stream", start
			    + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
			    + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"done\"}}\n\n"
			    + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
			    + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":1}}\n\n"
			    + stop );
			return;
		}
		String partial = JSON.std.asString( toolInput );
		send( exchange, "text/event-stream", start
		    + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_weather\",\"input\":{}}}\n\n"
		    + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":"
		    + partial + "}}\n\n"
		    + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
		    + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":1}}\n\n"
		    + stop );
	}

	/** OpenAI chat completions: the tool call's arguments travel as a JSON string */
	private static void handleOpenAI( HttpExchange exchange ) throws IOException {
		String raw = new String( exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
		rawBodies.add( raw );
		boolean toolDone = raw.contains( "\"role\":\"tool\"" );
		send( exchange, "application/json", toolDone
		    ? "{\"id\":\"c2\",\"object\":\"chat.completion\",\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"done\"},"
		        + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}"
		    : "{\"id\":\"c1\",\"object\":\"chat.completion\",\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null,"
		        + "\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"get_weather\",\"arguments\":"
		        + JSON.std.asString( toolInput )
		        + "}}]},\"finish_reason\":\"tool_calls\"}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}" );
	}

	/** Cohere v1 chat: the follow-up repeats each tool call in tool_results[].call */
	private static void handleCohere( HttpExchange exchange ) throws IOException {
		String raw = new String( exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8 );
		rawBodies.add( raw );
		boolean toolDone = raw.contains( "\"tool_results\"" );
		send( exchange, "application/json", toolDone
		    ? "{\"response_id\":\"r2\",\"generation_id\":\"g2\",\"text\":\"done\",\"finish_reason\":\"COMPLETE\"}"
		    : "{\"response_id\":\"r1\",\"generation_id\":\"g1\",\"text\":\"\",\"tool_calls\":[{\"name\":\"get_weather\",\"parameters\":" + toolInput
		        + "}],\"finish_reason\":\"COMPLETE\"}" );
	}

	private static void send( HttpExchange exchange, String contentType, String payload ) throws IOException {
		byte[] bytes = payload.getBytes( StandardCharsets.UTF_8 );
		exchange.getResponseHeaders().add( "Content-Type", contentType );
		exchange.sendResponseHeaders( 200, bytes.length );
		try ( OutputStream out = exchange.getResponseBody() ) {
			out.write( bytes );
		}
	}

	/** The `input` of the tool_use block the request sends back to the model */
	@SuppressWarnings( "unchecked" )
	private static Map<String, Object> toolUseInputOf( String raw ) throws IOException {
		Map<String, Object> body = JSON.std.mapFrom( raw );
		for ( Object message : ( List<Object> ) body.get( "messages" ) ) {
			Object content = ( ( Map<String, Object> ) message ).get( "content" );
			if ( content instanceof List ) {
				for ( Object block : ( List<Object> ) content ) {
					Map<String, Object> b = ( Map<String, Object> ) block;
					if ( "tool_use".equals( b.get( "type" ) ) ) {
						return ( Map<String, Object> ) b.get( "input" );
					}
				}
			}
		}
		throw new AssertionError( "the request has no tool_use block" );
	}

	/**
	 * Asserted on booleans, never on the body: a failure message that quotes the leaked headers would contain
	 * `x-api-key`, and PaidProviderGuard turns such a failure into a skip when paid providers are disabled.
	 */
	private static void assertNoLeak( String body ) {
		assertWithMessage( "the next request carries _chatRequest" ).that( body.contains( "_chatRequest" ) ).isFalse();
		assertWithMessage( "the next request carries the credential" ).that( body.contains( API_KEY ) ).isFalse();
	}

	@BeforeEach
	public void beforeEach() {
		rawBodies.clear();
		toolInput = "{\"city\":\"Madrid\"}";
		variables.put( Key.of( "stubURL" ), stubURL );
		variables.put( Key.of( "apiKey" ), API_KEY );
		variables.put( Key.of( "stubBase" ), stubBase );
		variables.put( Key.of( "awsSecret" ), AWS_SECRET );
	}

	// @formatter:off
	private static final String SETUP = """
	    sawChatRequest = false;
	    seenPayload    = "";
	    weather = aiTool( "get_weather", "Current weather for a city", ( required string city, string payload = "" ) => {
	        // the closure still gets the request
	        sawChatRequest = arguments.keyExists( "_chatRequest" ) && isObject( arguments._chatRequest );
	        seenPayload    = arguments.payload;
	        return "20C";
	    } );
	    claude = aiService( provider: "claude", options: { apiKey: apiKey } );
	    claude.setChatURL( stubURL );
	    chatReq = aiChatRequest( messages: "Weather in Madrid?", params: { tools: [ weather ] } );
	    """;
	// @formatter:on

	@DisplayName( "the tool loop does not send _chatRequest or the API key back to the model" )
	@Test
	public void testToolLoopDoesNotLeakTheRequest() throws IOException {
		runtime.executeSource( SETUP + "answer = claude.chat( chatReq );", context );

		assertThat( variables.getAsString( Key.of( "answer" ) ) ).isEqualTo( "done" );
		assertThat( variables.getAsBoolean( Key.of( "sawChatRequest" ) ) ).isTrue();
		assertThat( rawBodies ).hasSize( 2 );
		String second = rawBodies.get( 1 );
		assertNoLeak( second );
		assertThat( toolUseInputOf( second ) ).containsExactly( "city", "Madrid" );
	}

	@DisplayName( "the streamed tool loop does not send _chatRequest or the API key back to the model" )
	@Test
	public void testStreamedToolLoopDoesNotLeakTheRequest() throws IOException {
		// @formatter:off
		runtime.executeSource( SETUP + """
		    streamed = "";
		    claude.chatStream( chatReq, ( chunk ) => {
		        var text = chunk.choices?.first()?.delta?.content ?: "";
		        if( isSimpleValue( text ) ){
		            streamed &= text;
		        }
		    } );
		    """, context );
		// @formatter:on

		assertThat( variables.getAsString( Key.of( "streamed" ) ) ).isEqualTo( "done" );
		assertThat( variables.getAsBoolean( Key.of( "sawChatRequest" ) ) ).isTrue();
		assertThat( rawBodies ).hasSize( 2 );
		String second = rawBodies.get( 1 );
		assertNoLeak( second );
		assertThat( toolUseInputOf( second ) ).containsExactly( "city", "Madrid" );
	}

	@DisplayName( "coercing an argument for the closure leaves the model's tool call as it was" )
	@Test
	public void testCoercionLeavesTheToolCallIntact() throws IOException {
		// a string-typed param that the model sent as an object: the closure gets JSON text
		toolInput = "{\"city\":\"Madrid\",\"payload\":{\"unit\":\"C\"}}";
		runtime.executeSource( SETUP + "answer = claude.chat( chatReq );", context );

		assertThat( variables.getAsString( Key.of( "seenPayload" ) ) ).isEqualTo( "{\"unit\":\"C\"}" );
		Map<String, Object> input = toolUseInputOf( rawBodies.get( 1 ) );
		assertThat( input.keySet() ).containsExactly( "city", "payload" );
		assertThat( input.get( "payload" ) ).isEqualTo( Map.of( "unit", "C" ) );
	}

	@DisplayName( "OpenAI: the tool loop does not send _chatRequest or the API key back to the model" )
	@Test
	public void testOpenAIToolLoop() throws IOException {
		// @formatter:off
		runtime.executeSource( SETUP + """
		    openai = aiService( provider: "openai", options: { apiKey: apiKey } );
		    openai.setChatURL( stubBase & "/v1/chat/completions" );
		    answer = openai.chat( aiChatRequest( messages: "Weather in Madrid?", params: { tools: [ weather ] } ) );
		    """, context );
		// @formatter:on

		assertThat( variables.getAsString( Key.of( "answer" ) ) ).isEqualTo( "done" );
		assertThat( variables.getAsBoolean( Key.of( "sawChatRequest" ) ) ).isTrue();
		assertThat( rawBodies ).hasSize( 2 );
		assertNoLeak( rawBodies.get( 1 ) );
	}

	@DisplayName( "Cohere: the tool loop does not send _chatRequest or the API key back to the model" )
	@Test
	public void testCohereToolLoop() throws IOException {
		// @formatter:off
		runtime.executeSource( SETUP + """
		    // service and request built from the same options, as aiChat() does
		    opts   = { provider: "cohere", apiKey: apiKey };
		    cohere = aiService( provider: "cohere", options: opts );
		    cohere.setChatURL( stubBase & "/v1/chat" );
		    answer = cohere.chat( aiChatRequest( messages: "Weather in Madrid?", params: { tools: [ weather ] }, options: opts ) );
		    """, context );
		// @formatter:on

		assertThat( variables.getAsString( Key.of( "answer" ) ) ).isEqualTo( "done" );
		assertThat( variables.getAsBoolean( Key.of( "sawChatRequest" ) ) ).isTrue();
		assertThat( rawBodies ).hasSize( 2 );
		assertNoLeak( rawBodies.get( 1 ) );
	}

	@DisplayName( "Bedrock (Claude models): the tool loop does not send _chatRequest or the AWS secret back to the model" )
	@Test
	public void testBedrockClaudeToolLoop() throws IOException {
		// @formatter:off
		runtime.executeSource( SETUP + """
		    // service and request built from the same options, as aiChat() does; Bedrock takes
		    // its credentials as a struct in apiKey
		    opts = {
		        provider: "bedrock",
		        apiKey  : { region: "us-east-1", awsAccessKeyId: "AKIASTUBSTUBSTUB", awsSecretAccessKey: awsSecret },
		        baseURL : stubBase
		    };
		    bedrock = aiService( provider: "bedrock", options: opts );
		    answer  = bedrock.chat( aiChatRequest(
		        messages: "Weather in Madrid?",
		        params  : { model: "anthropic.claude-3-haiku-20240307-v1:0", tools: [ weather ] },
		        options : opts
		    ) );
		    """, context );
		// @formatter:on

		assertThat( variables.getAsString( Key.of( "answer" ) ) ).isEqualTo( "done" );
		assertThat( variables.getAsBoolean( Key.of( "sawChatRequest" ) ) ).isTrue();
		assertThat( rawBodies ).hasSize( 2 );
		String second = rawBodies.get( 1 );
		assertWithMessage( "the next request carries _chatRequest" ).that( second.contains( "_chatRequest" ) ).isFalse();
		assertWithMessage( "the next request carries the AWS secret" ).that( second.contains( AWS_SECRET ) ).isFalse();
	}
}
