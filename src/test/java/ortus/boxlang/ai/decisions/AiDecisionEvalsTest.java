package ortus.boxlang.ai.decisions;

import static com.google.common.truth.Truth.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Evals over several thresholds, in parallel, with failing samples
 */
public class AiDecisionEvalsTest extends BaseIntegrationTest {

	/**
	 * Run BoxLang code with a spam decision whose probability is the sample text
	 *
	 * @param source The code
	 */
	private void run( String source ) {
		runtime.executeSource(
		    """
		    spam = aiDecide().provider( "mock", { providerOptions: { mockAnswers: { isSpam: text => {
		        if( text == "broken" ) throw( type: "MyError", message: "boom" )
		        return val( text )
		    } } } } ).yesNo( "isSpam", "Spam?" )
		    sample = ( text, expected ) => { return { input: text, expected: { isSpam: expected } } }
		    samples = [ sample( "0.95", true ), sample( "0.75", true ), sample( "0.6", false ), sample( "0.1", false ) ]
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

	@DisplayName( "Every threshold is measured from one call per sample, and the best one is named" )
	@Test
	public void testThresholds() {
		run( """
		     calls = createObject( "java", "java.util.concurrent.atomic.AtomicInteger" ).init()
		     listener = ( data ) => { calls.incrementAndGet() }
		     boxRegisterInterceptor( listener, "beforeAIDecide" )
		     report = spam.evals( samples ).thresholds( [ 0.5, 0.7, 0.9 ] ).report()
		     question = report.questions.isSpam
		     best = question.bestThreshold
		     accuracies = question.thresholds.map( row => row.accuracy ).toList()
		     positives = question.thresholds.map( row => row.falsePositives ).toList()
		     negatives = question.thresholds.map( row => row.falseNegatives ).toList()
		     mainAccuracy = report.accuracy
		     plain = spam.evals( samples ).report().questions.isSpam.keyExists( "thresholds" )
		     sent = calls.get()
		     """ );
		assertThat( get( "sent" ) ).isEqualTo( "8" );
		assertThat( get( "best" ) ).isEqualTo( "0.7" );
		assertThat( get( "accuracies" ) ).isEqualTo( "0.75,1,0.75" );
		assertThat( get( "positives" ) ).isEqualTo( "1,0,0" );
		assertThat( get( "negatives" ) ).isEqualTo( "0,0,1" );
		assertThat( get( "mainAccuracy" ) ).isEqualTo( "0.75" );
		assertThat( get( "plain" ) ).isEqualTo( "false" );
	}

	@DisplayName( "A failed sample is reported and the others are still counted, even the first" )
	@Test
	public void testErrors() {
		run( """
		     report = spam.evals( [ sample( "broken", true ), sample( "0.9", true ), sample( "broken", false ), sample( "0.2", false ) ] ).report()
		     total = report.total
		     accuracy = report.accuracy
		     errors = report.errors.len()
		     message = report.errors[ 1 ].error
		     try { aiDecide().provider( "groq", { apiKey: "x" } ).yesNo( "isSpam", "Spam?" ).evals( samples ).report() } catch( any e ){ fatal = e.type }
		     try { spam.evals( samples ).thresholds( [ 5 ] ) } catch( any e ){ range = e.type }
		     """ );
		assertThat( get( "total" ) ).isEqualTo( "2" );
		assertThat( get( "accuracy" ) ).isEqualTo( "1" );
		assertThat( get( "errors" ) ).isEqualTo( "2" );
		assertThat( get( "message" ) ).contains( "boom" );
		assertThat( get( "fatal" ) ).isEqualTo( "UnsupportedCapability" );
		assertThat( get( "range" ) ).isEqualTo( "InvalidArgument" );
	}

	@DisplayName( "Samples run in parallel up to the concurrency limit" )
	@Test
	public void testParallel() {
		run( """
		     running = createObject( "java", "java.util.concurrent.atomic.AtomicInteger" ).init()
		     peak = createObject( "java", "java.util.concurrent.atomic.AtomicInteger" ).init()
		     slow = aiDecide().provider( "mock", { providerOptions: { mockAnswers: { isSpam: text => {
		         var now = running.incrementAndGet()
		         peak.accumulateAndGet( now, ( a, b ) => max( a, b ) )
		         sleep( 100 )
		         running.decrementAndGet()
		         return 0
		     } } } } ).yesNo( "isSpam", "Spam?" ).concurrency( 3 )
		     many = []
		     for( i = 1; i <= 10; i++ ) many.append( sample( "item #i#", false ) )
		     total = slow.evals( many ).report().total
		     max = peak.get()
		     """ );
		assertThat( get( "total" ) ).isEqualTo( "10" );
		assertThat( Integer.parseInt( get( "max" ) ) ).isGreaterThan( 1 );
		assertThat( Integer.parseInt( get( "max" ) ) ).isAtMost( 3 );
	}

}
