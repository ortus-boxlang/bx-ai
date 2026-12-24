package ortus.boxlang.ai.providers;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import ortus.boxlang.ai.BaseIntegrationTest;
import ortus.boxlang.runtime.scopes.Key;

/**
 * Live decision calls. A provider without a key in the environment is skipped.
 */
public class DecisionProvidersTest extends BaseIntegrationTest {

	@DisplayName( "Live decisions answer all three question types" )
	@ParameterizedTest( name = "{0} {1}" )
	@CsvSource( {
	    "novita,     '',                    NOVITA_API_KEY",
	    "novita,     autotrust/jev-27b-vl,  NOVITA_API_KEY",
	    "openrouter, '',                    OPENROUTER_API_KEY",
	    "typesafe,   '',                    TYPESAFE_API_KEY",
	    "perplexity, '',                    PERPLEXITY_API_KEY",
	    "cloudflare, '',                    CLOUDFLARE_API_KEY",
	    "openai,     '',                    OPENAI_API_KEY"
	} )
	public void testLiveDecision( String provider, String model, String keyName ) {
		String apiKey = dotenv.get( keyName, "" );
		assumeTrue( !apiKey.isEmpty(), keyName + " is not set" );

		variables.put( Key.of( "providerName" ), provider );
		variables.put( Key.of( "modelName" ), model );
		variables.put( Key.of( "key" ), apiKey );

		boolean completed = executeWithTimeoutHandling(
		    """
		    decision = aiDecide( params = { model: modelName }, options = { provider: providerName, apiKey: key, logResponseToConsole: true } )
		        .yesNo( "isSpam", "Is this message unsolicited spam?" )
		        .choice( "intent", "What does the sender want?", { sales: "Buy or ask about pricing", support: "Get help with a problem" } )
		        .score( "urgency", "How urgent is this message?", [ "not urgent", "soon", "immediately" ] )

		    response = decision.run( "CONGRATULATIONS!!! You WON a free iPhone. Click http://win.example and send your card number now." )
		    spam = response.getProbability( "isSpam" )
		    intent = response.getChoice( "intent" )
		    urgency = response.getScore( "urgency" )
		    """,
		    context
		);

		if ( completed ) {
			assertThat( ( ( Number ) variables.get( Key.of( "spam" ) ) ).doubleValue() ).isGreaterThan( 0.5 );
			assertThat( variables.get( Key.of( "intent" ) ).toString() ).isAnyOf( "sales", "support" );
			assertThat( ( ( Number ) variables.get( Key.of( "urgency" ) ) ).doubleValue() ).isAtLeast( 0.0 );
		}
	}

	@DisplayName( "Live decisions judge an image" )
	@ParameterizedTest( name = "{0}" )
	@CsvSource( {
	    "novita,     NOVITA_API_KEY",
	    "openrouter, OPENROUTER_API_KEY",
	    "typesafe,   TYPESAFE_API_KEY",
	    "perplexity, PERPLEXITY_API_KEY",
	    "cloudflare, CLOUDFLARE_API_KEY",
	    "openai,     OPENAI_API_KEY"
	} )
	public void testLiveImageDecision( String provider, String keyName ) throws Exception {
		String apiKey = dotenv.get( keyName, "" );
		assumeTrue( !apiKey.isEmpty(), keyName + " is not set" );

		variables.put( Key.of( "providerName" ), provider );
		variables.put( Key.of( "key" ), apiKey );
		variables.put( Key.of( "picture" ), redSquare() );

		boolean completed = executeWithTimeoutHandling(
		    """
		    color = aiDecide( options = { provider: providerName, apiKey: key, logResponseToConsole: true } )
		        .image( picture )
		        .choice( "color", "What color is the square in the image?", [ "red", "blue", "green" ] )
		        .run( "Look at the image." )
		        .getChoice( "color" )
		    """,
		    context
		);

		if ( completed ) {
			assertThat( variables.get( Key.of( "color" ) ).toString() ).isEqualTo( "red" );
		}
	}

	/**
	 * A 320x320 red PNG, large enough for every provider's minimum size
	 *
	 * @return The image as a data URI
	 */
	private static String redSquare() throws Exception {
		BufferedImage	image		= new BufferedImage( 320, 320, BufferedImage.TYPE_INT_RGB );
		Graphics2D		graphics	= image.createGraphics();
		graphics.setColor( Color.RED );
		graphics.fillRect( 0, 0, 320, 320 );
		graphics.dispose();
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		ImageIO.write( image, "png", bytes );
		return "data:image/png;base64," + Base64.getEncoder().encodeToString( bytes.toByteArray() );
	}

	@DisplayName( "The default provider list includes the decision only providers" )
	@Test
	public void testDecisionProvidersRegistered() {
		runtime.executeSource(
		    """
		    novita = aiService( "novita", { apiKey: "test" } ).getCapabilities()
		    typesafe = aiService( "typesafe", { apiKey: "test" } ).getCapabilities()
		    """,
		    context
		);
		assertThat( variables.get( Key.of( "novita" ) ).toString() ).contains( "decision" );
		assertThat( variables.get( Key.of( "typesafe" ) ).toString() ).contains( "decision" );
	}

}
