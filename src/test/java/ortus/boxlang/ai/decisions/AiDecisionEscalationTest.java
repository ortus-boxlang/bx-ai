package ortus.boxlang.ai.decisions;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Second opinions on unsure answers, and the trace of who answered what
 */
public class AiDecisionEscalationTest extends BaseIntegrationTest {

	/**
	 * Run BoxLang code with a first() factory: a mock decision with a spam and an intent question
	 *
	 * @param source The code
	 */
	private void run( String source ) {
		runtime.executeSource(
		    """
		    first = ( answers ) => aiDecide().provider( "mock", { providerOptions: { mockAnswers: answers } } )
		        .yesNo( "isSpam", "Spam?" )
		        .choice( "intent", "Want?", [ "sales", "support" ] )
		    opinion = ( answers ) => { return { model: "big", providerOptions: { mockAnswers: answers } } }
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

	@DisplayName( "Only the unsure question is asked again, and the second answer replaces the first" )
	@Test
	public void testEscalatesUnsure() {
		run( """
		     asked = []
		     listener = ( data ) => { asked.append( data.decisionRequest.getQuestions().keyList() ) }
		     boxRegisterInterceptor( listener, "beforeAIDecide" )
		     result = first( { isSpam: 0.55, intent: "sales" } )
		         .escalateTo( "mock", {}, opinion( { isSpam: 0.95, intent: "support" } ) )
		         .run( "hi" )
		     calls = asked.len()
		     reasked = asked[ 2 ]
		     spam = result.getProbability( "isSpam" )
		     intent = result.getChoice( "intent" )
		     escalated = result.getEscalated().toList()
		     spamModels = result.getTrace( "isSpam" ).map( e => e.model & ":" & e.used ).toList()
		     spamBy = result.getAnswer( "isSpam" ).model
		     intentBy = result.getAnswer( "intent" ).provider
		     intentTrace = result.getTrace( "intent" ).len()
		     """ );
		assertThat( get( "calls" ) ).isEqualTo( "2" );
		assertThat( get( "reasked" ) ).isEqualTo( "isSpam" );
		assertThat( get( "spam" ) ).isEqualTo( "0.95" );
		assertThat( get( "intent" ) ).isEqualTo( "sales" );
		assertThat( get( "escalated" ) ).isEqualTo( "isSpam" );
		assertThat( get( "spamModels" ) ).isEqualTo( "mock-decision:false,mock-decision:true" );
		assertThat( get( "spamBy" ) ).isEqualTo( "mock-decision" );
		assertThat( get( "intentBy" ).toLowerCase() ).isEqualTo( "mock" );
		assertThat( get( "intentTrace" ) ).isEqualTo( "1" );
	}

	@DisplayName( "Sure answers cost one call, and custom thresholds are honored" )
	@Test
	public void testThresholds() {
		run( """
		     sure = first( { isSpam: 0.95 } ).escalateTo( "mock", {}, opinion( { isSpam: 0 } ) ).run( "hi" )
		     sureList = sure.getEscalated().len()
		     narrow = first( { isSpam: 0.55 } ).escalateTo( "mock", { between: [ 0.45, 0.5 ] }, opinion( { isSpam: 0 } ) ).run( "hi" )
		     narrowList = narrow.getEscalated().len()
		     try { first( {} ).escalateTo( "mock", { betwen: [ 0, 1 ] } ) } catch( any e ){ typo = e.type }
		     try { first( {} ).escalateTo( "mock", { between: [ 0.8, 0.2 ] } ) } catch( any e ){ backwards = e.type }
		     """ );
		assertThat( get( "sureList" ) ).isEqualTo( "0" );
		assertThat( get( "narrowList" ) ).isEqualTo( "0" );
		assertThat( get( "typo" ) ).isEqualTo( "InvalidArgument" );
		assertThat( get( "backwards" ) ).isEqualTo( "InvalidArgument" );
	}

	@DisplayName( "A failed second opinion keeps the first answer, and the guard asks a human" )
	@Test
	public void testFailedEscalation() {
		run( """
		     import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;
		     broken = { model: "big", providerOptions: { mockFailure: true } }
		     result = first( { isSpam: 0.55 } ).escalateTo( "mock", {}, broken ).run( "hi" )
		     spam = result.getProbability( "isSpam" )
		     missing = result.getMissing().len()
		     error = result.getTrace( "isSpam" )[ 2 ].error
		     decision = aiDecide().provider( "mock", { providerOptions: { mockAnswers: { risk: 0.4 } } } ).escalateTo( "mock", {}, broken )
		     guard = new DecisionGuardMiddleware().withDecision( decision ).checkInput( "Injection?" )
		     suspended = guard.beforeAgentRun( { input: "hi" } ).isSuspended()
		     by = guard.getAuditTrail()[ 1 ].model
		     """ );
		assertThat( get( "spam" ) ).isEqualTo( "0.55" );
		assertThat( get( "missing" ) ).isEqualTo( "1" );
		assertThat( get( "error" ) ).contains( "Scripted mock failure" );
		assertThat( get( "suspended" ) ).isEqualTo( "true" );
		assertThat( get( "by" ) ).isEqualTo( "mock-decision" );
	}

	@DisplayName( "The trace keeps the failed fallback provider and every consensus answer" )
	@Test
	public void testFallbackAndConsensusTrace() {
		run( """
		     fell = aiDecide().provider( "groq", { apiKey: "x" } ).fallback( "mock" ).yesNo( "a", "A?" ).run( "hi" )
		     fellTrace = fell.getTrace( "a" ).map( e => e.provider & ":" & e.used ).toList()
		     together = aiDecide().consensus( [ "mock", "groq" ] ).yesNo( "a", "A?" ).run( "hi" )
		     together = together.getTrace( "a" ).map( e => e.provider & ":" & e.used ).toList()
		     """ );
		assertThat( get( "fellTrace" ).toLowerCase() ).isEqualTo( "groq:false,mock:true" );
		assertThat( get( "together" ).toLowerCase() ).isEqualTo( "mock:true,groq:false" );
	}

	@DisplayName( "A cached answer keeps its trace, and escalating twice does not grow the cache" )
	@Test
	public void testCachedTrace() {
		run( """
		     check = first( { isSpam: 0.55 } ).cacheFor( 5 ).escalateTo( "mock", {}, opinion( { isSpam: 0.9 } ) )
		     check.run( "cached input" )
		     again = check.run( "cached input" )
		     length = again.getTrace( "isSpam" ).len()
		     """ );
		assertThat( get( "length" ) ).isEqualTo( "2" );
	}

}
