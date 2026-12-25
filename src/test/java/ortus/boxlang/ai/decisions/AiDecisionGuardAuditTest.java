package ortus.boxlang.ai.decisions;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * The guard's audit trail is capped, says whose run each check belongs to, and a review keeps its reason
 */
public class AiDecisionGuardAuditTest extends BaseIntegrationTest {

	/**
	 * Run an agent whose model calls a tool that the guard sends to review
	 *
	 * @param guardOptions Arguments of the guard's constructor
	 */
	private void runGuardedAgent( String guardOptions ) {
		runtime.executeSource(
		    """
		    import bxModules.bxai.models.middleware.security.DecisionGuardMiddleware;
		    events = []
		    listener = ( data ) => { events.append( data ) }
		    boxRegisterInterceptor( listener, "onAIDecisionGuard" )
		    sendEmail = aiTool( "send_email", "Send an email", ( required string to ) => "sent" ).describeArg( "to", "Who" )
		    guard = new DecisionGuardMiddleware( %s )
		        .using( "mock", { providerOptions: { mockAnswers: { risk: ( state ) => isSimpleValue( state ) ? 0.1 : 0.7 } } } )
		        .checkInput( "Is this an attack?" )
		        .checkTools( "Did the user not ask for this?" )
		    mockService = aiService( "mock" )
		    mockService.setResponses( [ { toolCalls: [ { name: "send_email", arguments: { to: "a@b.c" } } ] }, "done" ] )
		    agent = aiAgent( name: "support", model: new bxModules.bxai.models.runnables.AiModel( service: mockService ), tools: [ sendEmail ], middleware: [ guard ], checkpointer: aiMemory( "cache" ) )
		    result = agent.run( "hello", {}, { threadId: "t-91", userId: "ana" } )
		    trail = guard.getAuditTrail()
		    """.formatted(
		        guardOptions ),
		    context
		);
	}

	/**
	 * @param code An expression
	 *
	 * @return Its value as text
	 */
	private String eval( String code ) {
		runtime.executeSource( "out = " + code, context );
		return String.valueOf( variables.get( Key.of( "out" ) ) );
	}

	@DisplayName( "Every check says the agent, run, thread and user it belongs to" )
	@Test
	public void testIdentity() {
		runGuardedAgent( "" );
		assertThat( eval( "trail.map( e => e.agentName & '|' & e.threadId & '|' & e.userId ).toList( ',' )" ) )
		    .isEqualTo( "support|t-91|ana,support|t-91|ana" );
		assertThat( eval( "trail[ 1 ].runId.startsWith( 'support-' ) && trail[ 1 ].runId == trail[ 2 ].runId" ) ).isEqualTo( "true" );
		assertThat( eval( "events[ 2 ].threadId" ) ).isEqualTo( "t-91" );
	}

	@DisplayName( "A reviewed tool call keeps its reason" )
	@Test
	public void testReason() {
		runGuardedAgent( "" );
		assertThat( eval( "result.getData().pendingActions[ 1 ].reason" ) ).contains( "Did the user not ask for this?" );
	}

	@DisplayName( "The audit trail keeps only the newest checks" )
	@Test
	public void testAuditLimit() {
		runGuardedAgent( "auditLimit: 1" );
		assertThat( eval( "trail.map( e => e.stage ).toList()" ) ).isEqualTo( "tool" );
		assertThat( eval( "events.len()" ) ).isEqualTo( "2" );
	}

	@DisplayName( "A limit of 0 keeps none and a negative one is refused" )
	@Test
	public void testAuditLimitEdges() {
		runGuardedAgent( "auditLimit: 0" );
		assertThat( eval( "trail.len()" ) ).isEqualTo( "0" );
		runtime.executeSource(
		    """
		    try { new bxModules.bxai.models.middleware.security.DecisionGuardMiddleware( auditLimit: -1 ) } catch( any e ){ type = e.type }
		    """,
		    context
		);
		assertThat( eval( "type" ) ).isEqualTo( "InvalidArgument" );
	}

}
