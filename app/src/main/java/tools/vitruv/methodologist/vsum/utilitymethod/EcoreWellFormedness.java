package tools.vitruv.methodologist.vsum.utilitymethod;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import tools.vitruv.methodologist.exception.InvalidEcoreException;
import tools.vitruv.methodologist.exception.UncheckedRuntimeException;

/**
 * Checks that {@code .ecore} content is well-formed XML, with the parser setup of {@link
 * EcoreTypeIndex}, which rejects doctype declarations and external entities.
 */
public final class EcoreWellFormedness {

  private EcoreWellFormedness() {}

  /**
   * Parses the content and fails if it is not well-formed XML. Parse errors are not printed.
   *
   * @param ecore the XMI content of the {@code .ecore} file
   * @throws InvalidEcoreException if the content is not well-formed XML
   */
  public static void requireWellFormed(byte[] ecore) {
    try {
      DocumentBuilder builder = EcoreTypeIndex.newDocumentBuilder();
      builder.setErrorHandler(new DefaultHandler());
      builder.parse(new ByteArrayInputStream(ecore));
    } catch (SAXException e) {
      throw new InvalidEcoreException(e);
    } catch (ParserConfigurationException | IOException e) {
      throw new UncheckedRuntimeException("Could not set up the ecore parser", e);
    }
  }
}
