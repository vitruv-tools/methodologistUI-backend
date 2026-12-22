package tools.vitruv.methodologist.vsum.utilitymethod;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;
import tools.vitruv.methodologist.exception.InvalidEcoreException;
import tools.vitruv.methodologist.exception.UncheckedRuntimeException;

/**
 * The namespace URIs an {@code .ecore} file declares and the other documents it references.
 *
 * <p>References are read from the attributes that hold cross-document links in Ecore XMI ({@code
 * eSuperTypes}, {@code eType}, {@code eClassifier}, {@code eExceptions}, {@code eOpposite}, {@code
 * eKeys}, {@code references}) and from {@code href} attributes, so they cover the supertypes and
 * the (generic) types of classes, references, attributes, operations and parameters. A reference is
 * kept as its location, the part before {@code #}, e.g. {@code
 * platform:/plugin/org.palladiosimulator.pcm/model/stoex.ecore}, {@code ../units.ecore} or an
 * {@code nsURI}. References within the same file, to a package the file declares, or to the
 * metamodels EMF ships (Ecore, XMLType, ...) are left out.
 *
 * @param declaredNsUris the namespace URIs of all packages and subpackages of the file
 * @param topLevelNames the names of the classifiers and subpackages of the root packages, which a
 *     reference {@code file.ecore#//Name/...} into this file starts with
 * @param externalLocations the locations of the other documents the file references, in document
 *     order, each with the first segments of the referenced fragments, e.g. {@code Identifier} for
 *     {@code identifier.ecore#//Identifier}
 */
public record EcoreReferences(
    Set<String> declaredNsUris,
    Set<String> topLevelNames,
    Map<String, Set<String>> externalLocations) {

  private static final List<String> REFERENCE_ATTRIBUTES =
      List.of(
          "eSuperTypes",
          "eType",
          "eClassifier",
          "eExceptions",
          "eOpposite",
          "eKeys",
          "references",
          "href");

  /** Namespace URIs and plugin paths of the metamodels that come with EMF itself. */
  private static final String EMF_NS_URI_PREFIX = "http://www.eclipse.org/emf/";

  private static final String EMF_PLUGIN_PATH = "org.eclipse.emf.";

  /** Creates the references with unmodifiable copies of the given collections, keeping order. */
  public EcoreReferences {
    declaredNsUris = Collections.unmodifiableSet(new LinkedHashSet<>(declaredNsUris));
    topLevelNames = Collections.unmodifiableSet(new LinkedHashSet<>(topLevelNames));
    Map<String, Set<String>> locations = new LinkedHashMap<>();
    externalLocations.forEach(
        (location, heads) ->
            locations.put(location, Collections.unmodifiableSet(new LinkedHashSet<>(heads))));
    externalLocations = Collections.unmodifiableMap(locations);
  }

  /**
   * Reads the declared namespace URIs and external references of an {@code .ecore} file.
   *
   * @param ecore the XMI content
   * @return the references
   * @throws InvalidEcoreException if the content is not well-formed XML
   */
  public static EcoreReferences read(byte[] ecore) {
    Element root = parse(ecore);
    Set<String> nsUris = new LinkedHashSet<>();
    Set<String> topLevelNames = new LinkedHashSet<>();
    Map<String, Set<String>> locations = new LinkedHashMap<>();
    Deque<Element> pending = new ArrayDeque<>();
    pending.push(root);
    while (!pending.isEmpty()) {
      Element element = pending.pop();
      collectNsUri(element, nsUris);
      collectTopLevelNames(element, topLevelNames);
      collectLocations(element, locations);
      pushChildren(element, pending);
    }
    locations.keySet().removeIf(location -> isInternal(location, nsUris));
    return new EcoreReferences(nsUris, topLevelNames, locations);
  }

  /**
   * Whether a location names an {@code .ecore} file rather than a namespace URI.
   *
   * @param location a location of {@link #externalLocations()}
   * @return {@code true} if the location ends with {@code .ecore}
   */
  public static boolean isFileLocation(String location) {
    return location.toLowerCase(Locale.ROOT).endsWith(".ecore");
  }

  /**
   * The decoded, lower-case file name of a location, e.g. {@code stoex.ecore} for {@code
   * platform:/plugin/org.palladiosimulator.pcm/model/stoex.ecore} or {@code my model.ecore} for
   * {@code ../my%20model.ecore}.
   *
   * @param location a file location or file name
   * @return the last path segment, percent-decoded and in lower case
   */
  public static String fileNameOf(String location) {
    String normalized = location.replace('\\', '/');
    int slash = normalized.lastIndexOf('/');
    String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
    return decode(name).toLowerCase(Locale.ROOT);
  }

  private static Element parse(byte[] ecore) {
    try {
      DocumentBuilder builder = EcoreTypeIndex.newDocumentBuilder();
      builder.setErrorHandler(new DefaultHandler());
      return builder.parse(new ByteArrayInputStream(ecore)).getDocumentElement();
    } catch (SAXException e) {
      throw new InvalidEcoreException(e);
    } catch (ParserConfigurationException | IOException e) {
      throw new UncheckedRuntimeException("Could not set up the ecore parser", e);
    }
  }

  private static void collectNsUri(Element element, Set<String> nsUris) {
    if (isPackage(element)) {
      String nsUri = element.getAttribute("nsURI").trim();
      if (!nsUri.isEmpty()) {
        nsUris.add(nsUri);
      }
    }
  }

  private static void collectTopLevelNames(Element element, Set<String> names) {
    if (!"EPackage".equals(localNameOf(element))) {
      return;
    }
    for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
      if (node instanceof Element child && isTopLevelChild(child)) {
        String name = child.getAttribute("name").trim();
        if (!name.isEmpty()) {
          names.add(name);
        }
      }
    }
  }

  private static void collectLocations(Element element, Map<String, Set<String>> locations) {
    for (String attribute : REFERENCE_ATTRIBUTES) {
      String value = element.getAttribute(attribute);
      if (value.isBlank()) {
        continue;
      }
      // A value lists one or more references, each optionally preceded by a type token
      // such as "ecore:EClass"; only the tokens with a fragment are references.
      for (String token : value.trim().split("\\s+")) {
        int hash = token.indexOf('#');
        if (hash > 0) {
          locations
              .computeIfAbsent(token.substring(0, hash), key -> new LinkedHashSet<>())
              .addAll(fragmentHead(token.substring(hash + 1)));
        }
      }
    }
  }

  /** The first segment of a fragment {@code //Name/...}; empty for other fragment forms. */
  private static Set<String> fragmentHead(String fragment) {
    if (!fragment.startsWith("//") || fragment.length() == 2) {
      return Set.of();
    }
    String path = fragment.substring(2);
    int slash = path.indexOf('/');
    return Set.of(slash >= 0 ? path.substring(0, slash) : path);
  }

  private static void pushChildren(Element element, Deque<Element> pending) {
    for (Node node = element.getLastChild(); node != null; node = node.getPreviousSibling()) {
      if (node instanceof Element child) {
        pending.push(child);
      }
    }
  }

  private static boolean isInternal(String location, Set<String> declaredNsUris) {
    return declaredNsUris.contains(location)
        || location.startsWith(EMF_NS_URI_PREFIX)
        || location.replace('\\', '/').contains("/" + EMF_PLUGIN_PATH);
  }

  private static boolean isPackage(Element element) {
    String localName = localNameOf(element);
    return "EPackage".equals(localName) || "eSubpackages".equals(localName);
  }

  private static boolean isTopLevelChild(Element child) {
    String localName = localNameOf(child);
    return "eClassifiers".equals(localName) || "eSubpackages".equals(localName);
  }

  private static String decode(String name) {
    try {
      return URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return name;
    }
  }

  private static String localNameOf(Element element) {
    return element.getLocalName() != null ? element.getLocalName() : element.getTagName();
  }
}
