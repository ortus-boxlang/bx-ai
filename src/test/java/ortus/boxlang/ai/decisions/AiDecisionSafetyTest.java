package ortus.boxlang.ai.decisions;

import static com.google.common.truth.Truth.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Keys, images and reasoning must not travel where they were not sent
 */
public class AiDecisionSafetyTest extends BaseIntegrationTest {

	private final List<String>	auth	= new CopyOnWriteArrayList<>();
	private final List<String>	bodies	= new CopyOnWriteArrayList<>();
	private HttpServer			server;

	/**
	 * Start a server that records what a decision endpoint receives
	 */
	@BeforeEach
	public void startServer() throws IOException {
		auth.clear();
		bodies.clear();
		server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		server.createContext( "/", exchange -> {
			auth.add( String.valueOf( exchange.getRequestHeaders().getFirst( "Authorization" ) ) );
			bodies.add( new String( exchange.getRequestBody().readAllBytes() ) );
			byte[] body = "{}".getBytes();
			exchange.sendResponseHeaders( 200, body.length );
			exchange.getResponseBody().write( body );
			exchange.close();
		} );
		server.start();
		variables.put( Key.of( "url" ), "http://127.0.0.1:" + server.getAddress().getPort() );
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
	 * @param source The code
	 */
	private void run( String source ) {
		runtime.executeSource( source, context );
	}

	/**
	 * @param name A variable set by the code
	 *
	 * @return Its value as text
	 */
	private String get( String name ) {
		return String.valueOf( variables.get( Key.of( name ) ) );
	}

	@DisplayName( "A model's key does not follow the pipeline to the decision provider" )
	@Test
	public void testModelKeyStaysWithTheModel() {
		run( """
		     check = aiDecide().provider( "openrouter", { apiKey: "DECISION-KEY", decisionURL: url } ).yesNo( "isSpam", "Spam?" )
		     try { aiModel( "mock", "MODEL-SECRET" ).to( check ).run( aiMessage( "hi" ).render() ) } catch( any e ){ error = e.message }
		     """ );
		assertThat( auth ).containsExactly( "Bearer DECISION-KEY" );
	}

	@DisplayName( "Changing the provider drops the old provider's key and endpoint" )
	@Test
	public void testProviderChangeDropsCredentials() {
		run( """
		     check = aiDecide().provider( "novita", { apiKey: "NOVITA-SECRET", decisionURL: url } ).yesNo( "isSpam", "Spam?" )
		     try { check.run( "hi", {}, { provider: "openrouter", apiKey: "OTHER", decisionURL: url } ) } catch( any e ){}
		     try { check.run( "hi", {}, { provider: "openrouter", decisionURL: url } ) } catch( any e ){}
		     try { check.provider( "openrouter", { decisionURL: url } ).run( "hi" ) } catch( any e ){}
		     """ );
		assertThat( auth.get( 0 ) ).isEqualTo( "Bearer OTHER" );
		assertThat( String.join( ",", auth ) ).doesNotContain( "NOVITA-SECRET" );
	}

	@DisplayName( "branch() gives the classifier neither the branch's key nor its chat params" )
	@Test
	public void testBranchKeepsKeyAndParams() {
		run( """
		     check = aiDecide().provider( "openrouter", { apiKey: "DECISION-KEY", decisionURL: url } )
		     router = check.branch( "Which?", { one: () => 1, two: () => 2 } ).otherwise( () => 0 )
		     try { router.run( "hi", { temperature: 0.2 }, { apiKey: "BRANCH-SECRET" } ) } catch( any e ){}
		     """ );
		assertThat( auth ).containsExactly( "Bearer DECISION-KEY" );
		assertThat( bodies.get( 0 ) ).doesNotContain( "temperature" );
	}

	@DisplayName( "image() returns a copy, so images do not pile up on a reused decision" )
	@Test
	public void testImagesDoNotAccumulate() {
		run( """
		     check = aiDecide().provider( "openrouter", { apiKey: "k", decisionURL: url } ).yesNo( "isCat", "Cat?" )
		     try { check.image( "data:image/png;base64,AAAA" ).run( "first" ) } catch( any e ){}
		     try { check.image( "data:image/png;base64,BBBB" ).run( "second" ) } catch( any e ){}
		     try { check.run( "third" ) } catch( any e ){}
		     """ );
		assertThat( bodies.get( 0 ) ).contains( "AAAA" );
		assertThat( bodies.get( 1 ) ).contains( "BBBB" );
		assertThat( bodies.get( 1 ) ).doesNotContain( "AAAA" );
		assertThat( bodies.get( 2 ) ).doesNotContain( "base64" );
	}

	@DisplayName( "aiDecide() does not change the decision passed to it" )
	@Test
	public void testBifDoesNotMutate() {
		run( """
		     shared = aiDecide().provider( "mock" ).yesNo( "a", "A?" )
		     changed = aiDecide( shared, { b: { type: "boolean", instructions: "B?" } }, { model: "other" }, { apiKey: "TENANT" } )
		     result = [ shared.getQuestions().keyExists( "b" ), shared.getMergedOptions().keyExists( "apiKey" ), shared.getMergedParams().keyExists( "model" ), changed.getQuestions().keyExists( "b" ), changed.getQuestions().keyExists( "a" ) ].toList()
		     """ );
		assertThat( get( "result" ) ).isEqualTo( "false,false,false,true,true" );
	}

	@DisplayName( "filter() throws the same error type for any item" )
	@Test
	public void testFanOutKeepsTheErrorType() {
		run( """
		     check = aiDecide().provider( "mock", { providerOptions: { mockAnswers: { match: text => {
		         if( text == "bad" ) throw( type: "MyDecisionError", message: "boom" )
		         return 1
		     } } } } )
		     try { check.filter( [ "good", "bad" ], "Ok?" ) } catch( any e ){ type = e.type }
		     """ );
		assertThat( get( "type" ) ).isEqualTo( "MyDecisionError" );
	}

	@DisplayName( "A withheld answer takes its reasoning with it" )
	@Test
	public void testGuardWithholdsReasoning() {
		run( """
		     import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;
		     guard = new DecisionGuardMiddleware().using( "mock", { providerOptions: { mockAnswers: { risk: text => text contains "SECRET" ? 1 : 0 } } } ).checkOutput( "Leak?" )
		     openai = guard.wrapLLMCall( {}, () => ( { choices: [ { message: { content: "fine", reasoning: "SECRET one", reasoning_content: "SECRET two" } } ] } ) )
		     claude = guard.wrapLLMCall( {}, () => ( { content: [ { type: "text", text: "fine" } ], reasoning: "SECRET three" } ) )
		     leaked = jsonSerialize( [ openai, claude ] ) contains "SECRET"
		     """ );
		assertThat( get( "leaked" ) ).isEqualTo( "false" );
	}

}
