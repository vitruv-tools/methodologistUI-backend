package tools.vitruv.methodologist.vsum.utilitymethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.vitruv.methodologist.exception.InvalidEcoreException;

class EcoreReferencesTest {

  private static final String IDENTIFIER_ECORE =
      "../../org.palladiosimulator.pcm/model/identifier.ecore";
  private static final String STOEX_ECORE =
      "platform:/plugin/de.uka.ipd.sdq.stoex/model/stoex.ecore";

  private static final String HEADER = """
      <?xml version="1.0" encoding="UTF-8"?>
      """;

  @Test
  void read_collectsLocationsOfSuperTypesTypesGenericTypesAndOperations() {
    String ecore =
        HEADER
            + """
            <ecore:EPackage xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="repository"
                nsURI="http://palladiosimulator.org/PalladioComponentModel/5.2" nsPrefix="pcm">
              <eClassifiers xsi:type="ecore:EClass" name="Component"
                  eSuperTypes="#//Local %s#//Identifier">
                <eStructuralFeatures xsi:type="ecore:EReference" name="spec"
                    eType="ecore:EClass %s#//Expression"/>
                <eStructuralFeatures xsi:type="ecore:EAttribute" name="name"
                    eType="ecore:EDataType http://www.eclipse.org/emf/2002/Ecore#//EString"/>
                <eStructuralFeatures xsi:type="ecore:EReference" name="unit">
                  <eGenericType>
                    <eClassifier href="http://sdq.ipd.uka.de/Units/1.0#//Unit"/>
                  </eGenericType>
                </eStructuralFeatures>
                <eOperations name="sample">
                  <eType href="probfunction.ecore#//ProbabilityFunction"/>
                  <eParameters name="seed">
                    <eType href="../random.ecore#//Seed"/>
                  </eParameters>
                </eOperations>
              </eClassifiers>
              <eClassifiers xsi:type="ecore:EClass" name="Local"/>
            </ecore:EPackage>
            """
                .formatted(IDENTIFIER_ECORE, STOEX_ECORE);

    EcoreReferences references = EcoreReferences.read(ecore.getBytes(StandardCharsets.UTF_8));

    assertThat(references.declaredNsUris())
        .containsExactly("http://palladiosimulator.org/PalladioComponentModel/5.2");
    assertThat(references.topLevelNames()).containsExactly("Component", "Local");
    assertThat(references.externalLocations())
        .containsEntry(IDENTIFIER_ECORE, Set.of("Identifier"))
        .containsEntry("probfunction.ecore", Set.of("ProbabilityFunction"));
    assertThat(references.externalLocations().keySet())
        .containsExactly(
            IDENTIFIER_ECORE,
            STOEX_ECORE,
            "http://sdq.ipd.uka.de/Units/1.0",
            "probfunction.ecore",
            "../random.ecore");
  }

  @Test
  void read_leavesOutReferencesToOwnPackagesAndToTheMetamodelsOfEmf() {
    String ecore =
        HEADER
            + """
            <ecore:EPackage xmlns:xmi="http://www.omg.org/XMI"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="root"
                nsURI="http://example.org/root">
              <eClassifiers xsi:type="ecore:EClass" name="A"
                  eSuperTypes="platform:/plugin/org.eclipse.emf.ecore/model/Ecore.ecore#//EObject">
                <eStructuralFeatures xsi:type="ecore:EReference" name="b"
                    eType="ecore:EClass http://example.org/root/sub#//B"/>
                <eStructuralFeatures xsi:type="ecore:EAttribute" name="x"
                    eType="ecore:EDataType http://www.eclipse.org/emf/2003/XMLType#//String"/>
                <eStructuralFeatures xsi:type="ecore:EAttribute" name="y"
                    eType="ecore:EDataType ../../org.eclipse.emf.ecore/model/XMLType.ecore#//Int"/>
              </eClassifiers>
              <eSubpackages name="sub" nsURI="http://example.org/root/sub">
                <eClassifiers xsi:type="ecore:EClass" name="B" eSuperTypes="#//A"/>
              </eSubpackages>
            </ecore:EPackage>
            """;

    EcoreReferences references = EcoreReferences.read(ecore.getBytes(StandardCharsets.UTF_8));

    assertThat(references.declaredNsUris())
        .containsExactly("http://example.org/root", "http://example.org/root/sub");
    assertThat(references.topLevelNames()).containsExactly("A", "sub");
    assertThat(references.externalLocations()).isEmpty();
  }

  @Test
  void read_readsAllPackagesOfAnXmiDocument() {
    String ecore =
        HEADER
            + """
            <xmi:XMI xmi:version="2.0" xmlns:xmi="http://www.omg.org/XMI"
                xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore">
              <ecore:EPackage name="first" nsURI="http://example.org/first">
                <eClassifiers xsi:type="ecore:EClass" name="A"
                    eSuperTypes="other.ecore#//Base"/>
              </ecore:EPackage>
              <ecore:EPackage name="second" nsURI="http://example.org/second"/>
            </xmi:XMI>
            """;

    EcoreReferences references = EcoreReferences.read(ecore.getBytes(StandardCharsets.UTF_8));

    assertThat(references.declaredNsUris())
        .containsExactly("http://example.org/first", "http://example.org/second");
    assertThat(references.externalLocations()).containsOnlyKeys("other.ecore");
  }

  @Test
  void read_rejectsMalformedXml() {
    byte[] malformed = "<ecore:EPackage".getBytes(StandardCharsets.UTF_8);

    assertThatThrownBy(() -> EcoreReferences.read(malformed))
        .isInstanceOf(InvalidEcoreException.class);
  }

  @Test
  void fileLocationHelpers_recognizeEcoreFilesAndTheirNames() {
    assertThat(EcoreReferences.isFileLocation("platform:/plugin/x/model/Stoex.ecore")).isTrue();
    assertThat(EcoreReferences.isFileLocation("http://sdq.ipd.uka.de/Units/1.0")).isFalse();
    assertThat(EcoreReferences.fileNameOf("platform:/plugin/x/model/Stoex.ecore"))
        .isEqualTo("stoex.ecore");
    assertThat(EcoreReferences.fileNameOf("..\\units.ecore")).isEqualTo("units.ecore");
    assertThat(EcoreReferences.fileNameOf("pcm.ecore")).isEqualTo("pcm.ecore");
    assertThat(EcoreReferences.fileNameOf("../My%20Model.ecore")).isEqualTo("my model.ecore");
    assertThat(EcoreReferences.fileNameOf("a+b.ecore")).isEqualTo("a+b.ecore");
    assertThat(EcoreReferences.fileNameOf("broken%zz.ecore")).isEqualTo("broken%zz.ecore");
  }
}
