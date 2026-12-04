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
package ortus.boxlang.ai.providers;

import static com.google.common.truth.Truth.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * The Anthropic Messages API accepts only `role` and `content` on each message and rejects anything else with
 * `messages.N.<key>: Extra inputs are not permitted`. The memories store a `timestamp` on every message, so an
 * agent with memory used to fail on its second turn, once the first turn came back from memory.
 * <p>
 * Runs offline against a local stub of /v1/messages that applies the same rule as the API.
 */
@DisplayName( "Claude messages payload" )
public class ClaudeMessagesPayloadTest extends BaseIntegrationTest {

	private static final Set<String>			ALLOWED_MESSAGE_KEYS	= Set.of( "role", "content" );
	private static HttpServer					stub;
	private static String						stubURL;
	/** Every request body the stub received, in order */
	private static List<Map<String, Object>>	seenBodies				= new CopyOnWriteArrayList<>();

	@BeforeAll
	public static void startStub() throws IOException {
		stub = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		stub.createContext( "/v1/messages", ClaudeMessagesPayloadTest::handleMessages );
		stub.start();
		stubURL = "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1/messages";
	}

	@AfterAll
	public static void stopStub() {
		if ( stub != null ) {
			stub.stop( 0 );
		}
	}

	@SuppressWarnings( "unchecked" )
	private static void handleMessages( HttpExchange exchange ) throws IOException {
		Map<String, Object> body = JSON.std.mapFrom( exchange.getRequestBody().readAllBytes() );
		seenBodies.add( body );

		List<Map<String, Object>> messages = ( List<Map<String, Object>> ) body.getOrDefault( "messages", List.of() );
		for ( int i = 0; i < messages.size(); i++ ) {
			for ( String key : messages.get( i ).keySet() ) {
				if ( !ALLOWED_MESSAGE_KEYS.contains( key ) ) {
					send( exchange, 400, "application/json",
					    "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"messages." + i + "." + key
					        + ": Extra inputs are not permitted\"}}" );
					return;
				}
			}
		}

		if ( Boolean.TRUE.equals( body.get( "stream" ) ) ) {
			send( exchange, 200, "text/event-stream",
			    "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[],\"usage\":{\"input_tokens\":1,\"output_tokens\":0}}}\n\n"
			        + "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n"
			        + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
			        + "event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
			        + "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":1}}\n\n"
			        + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n" );
			return;
		}

		send( exchange, 200, "application/json",
		    "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"stub\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],"
		        + "\"stop_reason\":\"end_turn\",\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}" );
	}

	private static void send( HttpExchange exchange, int status, String contentType, String payload ) throws IOException {
		byte[] bytes = payload.getBytes( StandardCharsets.UTF_8 );
		exchange.getResponseHeaders().add( "Content-Type", contentType );
		exchange.sendResponseHeaders( status, bytes.length );
		try ( OutputStream out = exchange.getResponseBody() ) {
			out.write( bytes );
		}
	}

	@SuppressWarnings( "unchecked" )
	private static List<Map<String, Object>> messagesOf( Map<String, Object> body ) {
		return ( List<Map<String, Object>> ) body.get( "messages" );
	}

	@BeforeEach
	public void beforeEach() {
		seenBodies.clear();
		variables.put( Key.of( "stubURL" ), stubURL );
	}

	@DisplayName( "a second turn from memory sends only role and content" )
	@Test
	public void testSecondTurnFromMemory() {
		// @formatter:off
		runtime.executeSource(
		    """
		        model = aiModel( provider: "claude", apiKey: "stub-key" );
		        model.getService().setChatURL( stubURL );
		        agent = aiAgent( name: "payload", model: model, memory: aiMemory( "window" ) );

		        first  = agent.run( "first turn" );
		        second = agent.run( "second turn" );
		    """,
		    context
		);
		// @formatter:on

		assertThat( variables.getAsString( Key.of( "second" ) ) ).isEqualTo( "ok" );
		assertThat( seenBodies ).hasSize( 2 );

		List<Map<String, Object>> messages = messagesOf( seenBodies.get( 1 ) );
		// first turn and its answer from memory, then the new turn
		assertThat( messages ).hasSize( 3 );
		for ( Map<String, Object> message : messages ) {
			assertThat( message.keySet() ).containsExactly( "role", "content" );
		}
		assertThat( messages.get( 0 ).get( "content" ) ).isEqualTo( "first turn" );
		assertThat( messages.get( 1 ).get( "role" ) ).isEqualTo( "assistant" );
		assertThat( messages.get( 2 ).get( "content" ) ).isEqualTo( "second turn" );
	}

	@DisplayName( "a streamed second turn from memory sends only role and content" )
	@Test
	public void testStreamedSecondTurnFromMemory() {
		// @formatter:off
		runtime.executeSource(
		    """
		        model = aiModel( provider: "claude", apiKey: "stub-key" );
		        model.getService().setChatURL( stubURL );
		        agent = aiAgent( name: "payload-stream", model: model, memory: aiMemory( "window" ) );

		        streamed = "";
		        for( turn in [ "first turn", "second turn" ] ){
		            streamed = "";
		            agent.stream(
		                onChunk: ( chunk ) => {
		                    var text = chunk.choices?.first()?.delta?.content ?: "";
		                    if( isSimpleValue( text ) ){
		                        streamed &= text;
		                    }
		                },
		                input: turn
		            );
		        }
		    """,
		    context
		);
		// @formatter:on

		assertThat( seenBodies ).hasSize( 2 );
		List<Map<String, Object>> messages = messagesOf( seenBodies.get( 1 ) );
		assertThat( messages ).hasSize( 3 );
		for ( Map<String, Object> message : messages ) {
			assertThat( message.keySet() ).containsExactly( "role", "content" );
		}
		assertThat( variables.getAsString( Key.of( "streamed" ) ) ).isEqualTo( "ok" );
	}

	@DisplayName( "system messages still go in the top level system field, not in messages" )
	@Test
	public void testSystemMessagesStayOutOfMessages() {
		// @formatter:off
		runtime.executeSource(
		    """
		        claude = aiService( provider: "claude", options: { apiKey: "stub-key" } );
		        claude.setChatURL( stubURL );
		        chatReq = aiChatRequest(
		            messages: [
		                { role: "system", content: "Be brief.", timestamp: now() },
		                { role: "user", content: "hello", timestamp: now() }
		            ]
		        );
		        answer = claude.chat( chatReq );
		    """,
		    context
		);
		// @formatter:on

		assertThat( seenBodies ).hasSize( 1 );
		Map<String, Object> body = seenBodies.get( 0 );
		assertThat( body.get( "system" ) ).isEqualTo( "Be brief." );
		List<Map<String, Object>> messages = messagesOf( body );
		assertThat( messages ).hasSize( 1 );
		assertThat( messages.get( 0 ).keySet() ).containsExactly( "role", "content" );
		assertThat( messages.get( 0 ).get( "content" ) ).isEqualTo( "hello" );
	}
}
