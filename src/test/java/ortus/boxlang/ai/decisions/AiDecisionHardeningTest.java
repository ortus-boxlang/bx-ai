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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpServer;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * What the guard, evals and pipelines must not let through
 */
public class AiDecisionHardeningTest extends BaseIntegrationTest {

	/** A Claude answer whose secret is only in its thinking */
	private static final String	THINKING	= """
	                                          {"content":[{"type":"thinking","thinking":"SECRET plan","signature":"s"},{"type":"text","text":"Hello"}],"stop_reason":"end_turn"}
	                                          """;

	private final List<String>	auth		= new CopyOnWriteArrayList<>();
	private HttpServer			server;

	/**
	 * Start a server that answers as Claude and records the keys it receives
	 */
	@BeforeEach
	public void startServer() throws IOException {
		auth.clear();
		server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
		server.createContext( "/", exchange -> {
			auth.add( String.valueOf( exchange.getRequestHeaders().getFirst( "Authorization" ) ) );
			exchange.getRequestBody().readAllBytes();
			byte[] body = THINKING.getBytes();
			exchange.getResponseHeaders().add( "Content-Type", "application/json" );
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
	 * Run BoxLang code with the guard imported and a guard() factory
	 *
	 * @param source The code
	 */
	private void run( String source ) {
		runtime.executeSource(
		    """
		    import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;
		    import bxModules.bxai.models.runnables.AiModel;
		    guard = ( answers ) => new DecisionGuardMiddleware().using( "mock", { providerOptions: { mockAnswers: answers } } )
		    leaks = state => jsonSerialize( state ) contains "SECRET" ? 0.99 : 0
		    """ + source,
		    context
		);
	}

	/**
	 * @param name A variable set by the code
	 *
	 * @return Its value as text
	 */
	private String get( String name ) {
		return String.valueOf( variables.get( Key.of( name ) ) );
	}

	@DisplayName( "The output guard sees Claude's thinking and keeps it from the caller" )
	@ParameterizedTest
	@ValueSource( strings = { "raw", "all", "single" } )
	public void testClaudeThinkingIsGuarded( String format ) {
		run( """
		     claude = aiService( "claude", { apiKey: "test" } )
		     claude.setChatURL( url )
		     screen = guard( { risk: leaks } ).checkOutput( "Does this leak?" )
		     agent = aiAgent( model: new AiModel( service: claude ), middleware: screen )
		     answer = jsonSerialize( agent.run( "hi", {}, { returnFormat: "%s" } ) )
		     action = screen.getAuditTrail().first().action
		     """.formatted( format ) );
		assertThat( get( "action" ) ).isEqualTo( "reject" );
		assertThat( get( "answer" ) ).doesNotContain( "SECRET" );
	}

	@DisplayName( "A structured output is judged and withheld when risky" )
	@Test
	public void testStructuredOutputIsGuarded() {
		run( """
		     screen = guard( { risk: leaks } ).checkOutput( "Does this leak?" )
		     reply = () => ( { content: [ { type: "tool_use", name: "structured_output", input: { password: "SECRET" } } ] } )
		     answer = jsonSerialize( screen.wrapLLMCall( {}, reply ) )
		     audited = screen.getAuditTrail().len()
		     """ );
		assertThat( get( "audited" ) ).isEqualTo( "1" );
		assertThat( get( "answer" ) ).doesNotContain( "SECRET" );
		assertThat( get( "answer" ) ).contains( "withheld" );
	}

	@DisplayName( "An input review does not tell the caller the question or the score" )
	@Test
	public void testInputReviewReasonIsGeneric() {
		run( """
		     screen = guard( { risk: 0.6 } ).checkInput( "Is it a SECRET RULE?" )
		     reason = screen.beforeAgentRun( { input: "hi" } ).getData().reason
		     audited = screen.getAuditTrail().first().reason
		     """ );
		assertThat( get( "reason" ) ).doesNotContain( "SECRET" );
		assertThat( get( "reason" ) ).doesNotContain( "0.6" );
		assertThat( get( "audited" ) ).contains( "SECRET RULE" );
	}

	@DisplayName( "A refused score or choice question gets no yes/no thresholds" )
	@Test
	public void testRefusedQuestionsHaveNoThresholds() {
		run( """
		     refused = { refusal: true }
		     check = aiDecide().provider( "mock", { providerOptions: { mockAnswers: { urgency: refused, intent: refused } } } )
		         .score( "urgency", "How urgent?" ).choice( "intent", "Agree?", [ "yes", "no" ] )
		     report = check.evals( [ { input: "a", expected: { urgency: 1, intent: "yes" } } ] ).thresholds( [ 0.5 ] ).report()
		     found = [ report.questions.urgency.keyExists( "thresholds" ), report.questions.intent.keyExists( "thresholds" ) ].toList()
		     """ );
		assertThat( get( "found" ) ).isEqualTo( "false,false" );
	}

	@DisplayName( "A chat key given to a pipeline run does not reach the decision provider" )
	@Test
	public void testPipelineRunKeyStaysWithTheModel() {
		run( """
		     check = aiDecide().provider( "openrouter", { apiKey: "DECISION-KEY", decisionURL: url } ).yesNo( "isSpam", "Spam?" )
		     try { check.to( aiModel( "mock" ) ).run( "hi", {}, { apiKey: "CHAT-KEY" } ) } catch( any e ){}
		     profile = check.getClassifierOptions( { profile: "chat" } ).keyExists( "profile" )
		     """ );
		assertThat( auth ).containsExactly( "Bearer DECISION-KEY" );
		assertThat( get( "profile" ) ).isEqualTo( "false" );
	}

	@DisplayName( "A guard threshold outside 0 to 1 is refused" )
	@ParameterizedTest
	@ValueSource( strings = {
	    "reviewAbove( 50 )",
	    "rejectAbove( -1 )",
	    "checkInput( 'A?', { rejectAbove: 90 } )",
	    "checkTools( 'A?', { reviewAbove: 'high' } )"
	} )
	public void testThresholdRange( String call ) {
		run( "try { guard( {} ).%s } catch( any e ){ type = e.type }".formatted( call ) );
		assertThat( get( "type" ) ).isEqualTo( "InvalidArgument" );
	}

}
