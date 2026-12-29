package ortus.boxlang.ai.util;

import static com.google.common.truth.Truth.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Retries of provider requests against a local server. BoxLang retries from 1.20 on, so on older
 * runtimes each request is asserted to be sent exactly once.
 */
public class HttpRetryTest extends BaseIntegrationTest {

	private final AtomicInteger	calls	= new AtomicInteger();
	private volatile int		failures;
	private volatile int		failureStatus;
	private HttpServer			server;

	/**
	 * Start a server that fails the first {@code failures} requests, then answers
	 */
	@BeforeEach
	public void startServer() throws IOException {
		calls.set( 0 );
		failures		= 2;
		failureStatus	= 429;
		server			= HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		server.createContext( "/", exchange -> {
			String	request	= new String( exchange.getRequestBody().readAllBytes() );
			boolean	ok		= calls.incrementAndGet() > failures;
			boolean	stream	= request.contains( "\"stream\":true" );
			String	answer	= "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"hello\"}}],\"data\":[{\"id\":\"m\"}]}";
			if ( stream ) {
				answer = "data: {\"choices\":[{\"delta\":{\"content\":\"hello\"}}]}\n\ndata: [DONE]\n\n";
			}
			byte[] body = ( ok ? answer : "{\"error\":{\"message\":\"slow down\"}}" ).getBytes();
			exchange.getResponseHeaders().add( "Content-Type", ok && stream ? "text/event-stream" : "application/json" );
			if ( !ok ) {
				exchange.getResponseHeaders().add( "Retry-After", "0" );
			}
			exchange.sendResponseHeaders( ok ? 200 : failureStatus, body.length );
			exchange.getResponseBody().write( body );
			exchange.close();
		} );
		server.start();
		variables.put( Key.of( "url" ), "http://127.0.0.1:" + server.getAddress().getPort() );
		run( """
		     parts = listToArray( server.boxlang.version, "." )
		     retrying = val( parts[ 1 ] ) > 1 || val( parts[ 2 ] ) >= 20
		     service = aiService( "openai", { apiKey: "test" } ).setChatURL( url )
		     """ );
	}

	/**
	 * Stop the server
	 */
	@AfterEach
	public void stopServer() {
		server.stop( 0 );
	}

	/**
	 * Run BoxLang code in the test context
	 *
	 * @param code The code
	 */
	private void run( String code ) {
		runtime.executeSource( code, context );
	}

	/**
	 * @return The calls a request that fails twice should make on this runtime
	 */
	private int retriedCalls() {
		return ( Boolean ) variables.get( Key.of( "retrying" ) ) ? 3 : 1;
	}

	@DisplayName( "Chat is retried by default when rate limited" )
	@Test
	public void testChat() {
		run( "try { service.chat( aiChatRequest( 'hi' ) ) } catch( any e ){}" );
		assertThat( calls.get() ).isEqualTo( retriedCalls() );
	}

	@DisplayName( "retries: 0 on the call sends chat once" )
	@Test
	public void testRetriesOff() {
		run( "try { service.chat( aiChatRequest( 'hi', {}, { retries: 0 } ) ) } catch( any e ){}" );
		assertThat( calls.get() ).isEqualTo( 1 );
	}

	@DisplayName( "A rejected stream is retried, and works on every runtime" )
	@Test
	public void testStream() {
		run( """
		     text = ""
		     try {
		         service.chatStream( aiChatRequest( "hi" ), chunk => { text &= chunk.choices?.first()?.delta?.content ?: "" } )
		     } catch( any e ){
		         error = e.message
		     }
		     """ );
		assertThat( calls.get() ).isEqualTo( retriedCalls() );
		if ( retriedCalls() == 3 ) {
			assertThat( variables.get( Key.of( "text" ) ).toString() ).isEqualTo( "hello" );
		}
	}

	@DisplayName( "A write is not retried on a gateway error, which may hide a finished request" )
	@Test
	public void testWriteNotRetriedOn502() {
		failureStatus = 502;
		run( "try { service.chat( aiChatRequest( 'hi' ) ) } catch( any e ){}" );
		assertThat( calls.get() ).isEqualTo( 1 );
	}

	@DisplayName( "A read is retried on a gateway error" )
	@Test
	public void testReadRetriedOn502() {
		failureStatus = 502;
		run( "try { aiService( 'openai-compatible', { apiKey: 'test', baseURL: url } ).listModels() } catch( any e ){}" );
		assertThat( calls.get() ).isEqualTo( retriedCalls() );
	}

	@DisplayName( "An Ollama stream is read line by line, so a rejected one is not retried" )
	@Test
	public void testOllamaStreamNotRetried() {
		run( """
		     try {
		         aiService( "ollama" ).setChatURL( url ).chatStream( aiChatRequest( "hi" ), chunk => {} )
		     } catch( any e ){
		         error = e.message
		     }
		     """ );
		// The error body reaches the chunk callback, after which BoxLang does not replay a request
		assertThat( calls.get() ).isEqualTo( 1 );
	}

	@DisplayName( "Bedrock honors the retries of the call" )
	@Test
	public void testBedrockRetriesOfTheCall() {
		run( """
		     options = { region: "us-east-1", awsAccessKeyId: "test", awsSecretAccessKey: "test", baseURL: url }
		     bedrock = aiService( "bedrock", options )
		     try { bedrock.chat( aiChatRequest( "hi", {}, { retries: 0 } ) ) } catch( any e ){}
		     """ );
		assertThat( calls.get() ).isEqualTo( 1 );

		calls.set( 0 );
		run( "try { bedrock.chat( aiChatRequest( 'hi' ) ) } catch( any e ){}" );
		assertThat( calls.get() ).isEqualTo( retriedCalls() );
	}

	@DisplayName( "retries() works on the fluent image, speech and transcription builders" )
	@Test
	public void testFluentRetries() {
		run( """
		     result = [
		         aiImage().prompt( "a cat" ).retries( 4 ).getRetries(),
		         aiSpeak().of( "hi" ).retries( 5 ).getRetries(),
		         aiTranscribe().retries( 6 ).getRetries(),
		         aiChatRequest( "hi" ).retries( 2 ).getRetries(),
		         aiImage().retries( 0 ).withOptions( { timeout: 5 } ).getRetries()
		     ].toList()
		     try { aiSpeak().of( "hi" ).provider( "openai" ).apiKey( "test" ).withOptions( { speechURL: url, baseURL: url } ).retries( 0 ).speak() } catch( any e ){ error = e.message }
		     """ );
		assertThat( variables.get( Key.of( "result" ) ).toString() ).isEqualTo( "4,5,6,2,0" );
		assertThat( calls.get() ).isEqualTo( 1 );
	}

	@DisplayName( "The call beats the provider settings, which beat the global setting" )
	@Test
	public void testPrecedence() {
		Object	providers	= moduleRecord.settings.get( Key.of( "providers" ) );
		Object	global		= moduleRecord.settings.get( Key.of( "retries" ) );
		try {
			run( """
			     import bxModules.bxai.models.util.HttpRetry;
			     settings = getModuleInfo( "bxai" ).settings
			     byDefault = HttpRetry::retries( -1, "openai" )
			     settings.retries = 1
			     global = HttpRetry::retries( -1, "openai" )
			     settings.providers = { openai: { retries: 2 } }
			     provider = HttpRetry::retries( -1, "openai" )
			     call = HttpRetry::retries( 5, "openai" )
			     result = [ byDefault, global, provider, call ].toList()
			     """ );
		} finally {
			moduleRecord.settings.put( Key.of( "providers" ), providers );
			moduleRecord.settings.put( Key.of( "retries" ), global );
		}
		assertThat( variables.get( Key.of( "result" ) ).toString() ).isEqualTo( "3,1,2,5" );
	}

}
