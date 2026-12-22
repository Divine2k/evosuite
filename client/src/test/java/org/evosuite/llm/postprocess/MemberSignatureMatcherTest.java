package org.evosuite.llm.postprocess;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.evosuite.llm.postprocess.JavaSourceDocumentationExtractor.MemberDocumentation;
import org.evosuite.llm.postprocess.MemberSignatureMatcher.MatchStatus;
import org.evosuite.llm.postprocess.MemberSignatureMatcher.SignatureMatch;
import org.evosuite.testcase.DefaultTestCase;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.numeric.IntPrimitiveStatement;
import org.evosuite.testcase.variable.VariableReference;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemberSignatureMatcherTest {

    private final JavaSourceDocumentationExtractor extractor = new JavaSourceDocumentationExtractor();
    private final MemberSignatureMatcher matcher = new MemberSignatureMatcher();

    @Test
    void matchesOverloadedMethodsArraysVarargsAndImportShadowing() throws Exception {
        String source = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.util.Date;",
                "import java.util.List;",
                "import java.util.*;",
                "public class MatcherOverloadFixture {",
                "    /** One int overload. */",
                "    public void compute(int a) {}",
                "    /** Int and double overload. */",
                "    public void compute(int a, double b) {}",
                "    /** C-style int array overload. */",
                "    public void compute(int a[]) {}",
                "    /** 2D int array overload. */",
                "    public void compute(int[][] a) {}",
                "    /** Imported java.util.Date overload. */",
                "    public void record(Date when) {}",
                "    /** Fully-qualified java.sql.Date overload. */",
                "    public void record(java.sql.Date when) {}",
                "    /** Wildcard and nested type overload. */",
                "    public void inspect(List<String> items, Map.Entry<String, Integer> entry) {}",
                "    /** Varargs string overload. */",
                "    public void tag(String prefix, String... labels) {}",
                "    /** Varargs array overload. */",
                "    public void tagMatrix(String[]... rows) {}",
                "}");

        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> type = extractor.findTypeDeclaration(cu, MatcherOverloadFixture.class.getName()).get();

        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("compute", int.class),
                "One int overload.");
        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("compute", int.class, double.class),
                "Int and double overload.");
        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("compute", int[].class),
                "C-style int array overload.");
        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("compute", int[][].class),
                "2D int array overload.");
        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("record", Date.class),
                "Imported java.util.Date overload.");
        assertMatchedJavadoc(cu, type, MatcherOverloadFixture.class.getMethod("record", java.sql.Date.class),
                "Fully-qualified java.sql.Date overload.");
        assertMatchedJavadoc(cu, type,
                MatcherOverloadFixture.class.getMethod("inspect", List.class, Map.Entry.class),
                "Wildcard and nested type overload.");
        assertMatchedJavadoc(cu, type,
                MatcherOverloadFixture.class.getMethod("tag", String.class, String[].class),
                "Varargs string overload.");
        assertMatchedJavadoc(cu, type,
                MatcherOverloadFixture.class.getMethod("tagMatrix", String[][].class),
                "Varargs array overload.");
    }

    @Test
    void matchesGenericsTypeErasureBoundedAndShadowedTypeParameters() throws Exception {
        String source = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "public class MatcherGenericFixture<T extends Number> {",
                "    /** Class-level bounded type parameter. */",
                "    public void acceptClassType(T value) {}",
                "    /** Static method with its own unbounded type parameter. */",
                "    public static <T> void acceptStaticType(T value) {}",
                "    /** Instance method shadowing class type parameter. */",
                "    public <T> void acceptShadowedType(T value) {}",
                "    /** Chained type parameter bounds. */",
                "    public <A extends CharSequence, B extends A> void acceptChained(B value) {}",
                "    /** Generic array parameter. */",
                "    public void acceptArray(T[] values) {}",
                "    /** Generic varargs parameter. */",
                "    public <U> void acceptVarargs(U... values) {}",
                "    /** Generic constructor. */",
                "    public <X extends CharSequence> MatcherGenericFixture(X initial) {}",
                "    public class NonStaticInner {",
                "        /** Uses enclosing class type parameter. */",
                "        public void acceptOuterType(T value) {}",
                "    }",
                "}");

        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> outerType = extractor.findTypeDeclaration(cu, MatcherGenericFixture.class.getName()).get();

        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptClassType", Number.class),
                "Class-level bounded type parameter.");
        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptStaticType", Object.class),
                "Static method with its own unbounded type parameter.");
        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptShadowedType", Object.class),
                "Instance method shadowing class type parameter.");
        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptChained", CharSequence.class),
                "Chained type parameter bounds.");
        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptArray", Number[].class),
                "Generic array parameter.");
        assertMatchedJavadoc(cu, outerType,
                MatcherGenericFixture.class.getMethod("acceptVarargs", Object[].class),
                "Generic varargs parameter.");

        Constructor<?> genericCtor = MatcherGenericFixture.class.getConstructor(CharSequence.class);
        SignatureMatch ctorMatch = matcher.matchConstructor(cu, outerType, genericCtor);
        assertEquals(MatchStatus.MATCHED, ctorMatch.status());
        assertEquals("Generic constructor.",
                extractor.extractMemberJavadoc(ctorMatch.declaration().get()).get());

        TypeDeclaration<?> innerType = extractor
                .findTypeDeclaration(cu, MatcherGenericFixture.NonStaticInner.class.getName()).get();
        assertMatchedJavadoc(cu, innerType,
                MatcherGenericFixture.NonStaticInner.class.getMethod("acceptOuterType", Number.class),
                "Uses enclosing class type parameter.");
    }

    @Test
    void matchesExplicitImplicitInnerStaticAndEnumConstructors() throws Exception {
        String source = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Outer container docs. */",
                "public class MatcherConstructorFixture {",
                "    public class ImplicitInner {}",
                "    public class ExplicitInner {",
                "        /** No-arg inner ctor. */",
                "        public ExplicitInner() {}",
                "        /** Labeled inner ctor. */",
                "        public ExplicitInner(String label) {}",
                "    }",
                "    public static class StaticNested {",
                "        /** Static nested int ctor. */",
                "        public StaticNested(int count) {}",
                "    }",
                "    /** Mode enum docs. */",
                "    public enum Mode {",
                "        FAST(1), SLOW(2);",
                "        /** Enum ctor with weight. */",
                "        Mode(int weight) {}",
                "    }",
                "}");

        CompilationUnit cu = extractor.parse(source).compilationUnit().get();

        TypeDeclaration<?> outerType = extractor
                .findTypeDeclaration(cu, MatcherConstructorFixture.class.getName()).get();
        SignatureMatch outerDefault = matcher.matchConstructor(
                cu, outerType, MatcherConstructorFixture.class.getDeclaredConstructor());
        assertEquals(MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR, outerDefault.status());
        assertTrue(outerDefault.isImplicitDefaultConstructor());
        assertTrue(outerDefault.hasDocumentationTarget());
        assertFalse(outerDefault.declaration().isPresent());

        TypeDeclaration<?> implicitInner = extractor
                .findTypeDeclaration(cu, MatcherConstructorFixture.ImplicitInner.class.getName()).get();
        SignatureMatch implicitInnerMatch = matcher.matchConstructor(
                cu,
                implicitInner,
                MatcherConstructorFixture.ImplicitInner.class.getDeclaredConstructor(MatcherConstructorFixture.class));
        assertEquals(MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR, implicitInnerMatch.status());

        TypeDeclaration<?> explicitInner = extractor
                .findTypeDeclaration(cu, MatcherConstructorFixture.ExplicitInner.class.getName()).get();
        SignatureMatch innerNoArg = matcher.matchConstructor(
                cu,
                explicitInner,
                MatcherConstructorFixture.ExplicitInner.class.getDeclaredConstructor(MatcherConstructorFixture.class));
        assertEquals(MatchStatus.MATCHED, innerNoArg.status());
        assertEquals("No-arg inner ctor.", extractor.extractMemberJavadoc(innerNoArg.declaration().get()).get());

        SignatureMatch innerLabeled = matcher.matchConstructor(
                cu,
                explicitInner,
                MatcherConstructorFixture.ExplicitInner.class
                        .getDeclaredConstructor(MatcherConstructorFixture.class, String.class));
        assertEquals(MatchStatus.MATCHED, innerLabeled.status());
        assertEquals("Labeled inner ctor.", extractor.extractMemberJavadoc(innerLabeled.declaration().get()).get());

        TypeDeclaration<?> staticNested = extractor
                .findTypeDeclaration(cu, MatcherConstructorFixture.StaticNested.class.getName()).get();
        SignatureMatch staticMatch = matcher.matchConstructor(
                cu,
                staticNested,
                MatcherConstructorFixture.StaticNested.class.getDeclaredConstructor(int.class));
        assertEquals(MatchStatus.MATCHED, staticMatch.status());
        assertEquals("Static nested int ctor.", extractor.extractMemberJavadoc(staticMatch.declaration().get()).get());

        TypeDeclaration<?> modeEnum = extractor
                .findTypeDeclaration(cu, MatcherConstructorFixture.Mode.class.getName()).get();
        SignatureMatch enumCtor = matcher.matchConstructor(
                cu,
                modeEnum,
                MatcherConstructorFixture.Mode.class.getDeclaredConstructor(String.class, int.class, int.class));
        assertEquals(MatchStatus.MATCHED, enumCtor.status());
        assertEquals("Enum ctor with weight.", extractor.extractMemberJavadoc(enumCtor.declaration().get()).get());

        SignatureMatch enumSyntheticValues = matcher.matchMethod(
                cu,
                modeEnum,
                MatcherConstructorFixture.Mode.class.getMethod("values"));
        assertEquals(MatchStatus.NOT_FOUND, enumSyntheticValues.status());
    }

    @Test
    void matchesStatementsAndInheritedNestedParameterTypes() throws Exception {
        String source = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "/** Base docs. */",
                "class MatcherInheritedBaseFixture {",
                "    public static class Token {}",
                "}",
                "/** Sub docs. */",
                "class MatcherInheritedSubFixture extends MatcherInheritedBaseFixture {",
                "    /** Sub constructor docs. */",
                "    public MatcherInheritedSubFixture() {}",
                "    /** Consumes inherited nested Token. */",
                "    public int consume(Token token) { return 1; }",
                "}");

        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> subType = extractor
                .findTypeDeclaration(cu, MatcherInheritedSubFixture.class.getName()).get();

        DefaultTestCase test = new DefaultTestCase();
        IntPrimitiveStatement intStmt = new IntPrimitiveStatement(test, 3);
        test.addStatement(intStmt);
        ConstructorStatement tokenCtor = new ConstructorStatement(
                test,
                new GenericConstructor(MatcherInheritedBaseFixture.Token.class.getDeclaredConstructor(),
                        MatcherInheritedBaseFixture.Token.class),
                Collections.emptyList());
        VariableReference tokenRef = test.addStatement(tokenCtor);
        ConstructorStatement subCtor = new ConstructorStatement(
                test,
                new GenericConstructor(MatcherInheritedSubFixture.class.getDeclaredConstructor(),
                        MatcherInheritedSubFixture.class),
                Collections.emptyList());
        VariableReference subRef = test.addStatement(subCtor);
        MethodStatement consumeStmt = new MethodStatement(
                test,
                new GenericMethod(
                        MatcherInheritedSubFixture.class.getMethod("consume", MatcherInheritedBaseFixture.Token.class),
                        MatcherInheritedSubFixture.class),
                subRef,
                Collections.singletonList(tokenRef));
        test.addStatement(consumeStmt);

        assertEquals(MatchStatus.NOT_FOUND, matcher.matchStatement(cu, subType, intStmt).status());

        SignatureMatch ctorMatch = matcher.matchStatement(cu, subType, subCtor);
        assertEquals(MatchStatus.MATCHED, ctorMatch.status());
        MemberDocumentation ctorDoc = extractor.extractMemberDocumentation(subType, ctorMatch.declaration().get());
        assertEquals("Sub docs.", ctorDoc.classJavadoc().get());
        assertEquals("Sub constructor docs.", ctorDoc.memberJavadoc().get());

        SignatureMatch methodMatch = matcher.matchStatement(cu, subType, consumeStmt);
        assertEquals(MatchStatus.MATCHED, methodMatch.status());
        MemberDocumentation methodDoc = extractor.extractMemberDocumentation(subType, methodMatch.declaration().get());
        assertEquals("Consumes inherited nested Token.", methodDoc.memberJavadoc().get());
    }

    @Test
    void doesNotMatchArrayWhenVarargsFlagDiffers() throws Exception {
        String source = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "public class MatcherOverloadFixture {",
                "    public void tag(String prefix, String[] labels) {}",
                "}");
        CompilationUnit cu = extractor.parse(source).compilationUnit().get();
        TypeDeclaration<?> type = extractor.findTypeDeclaration(cu, MatcherOverloadFixture.class.getName()).get();

        Method varargsMethod = MatcherOverloadFixture.class.getMethod("tag", String.class, String[].class);
        assertTrue(varargsMethod.isVarArgs());
        SignatureMatch mismatch = matcher.matchMethod(cu, type, varargsMethod);
        assertEquals(MatchStatus.NOT_FOUND, mismatch.status());
    }

    @Test
    void doesNotLetSupertypeSimpleNameShadowExplicitImportsForSelfOrQualifiedNestedTypes() throws Exception {
        String listSource = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import java.awt.List;",
                "public abstract class MatcherShadowedListFixture implements java.util.List<String> {",
                "    /** Imported java.awt.List overload. */",
                "    public void consume(List value) {}",
                "    /** Fully-qualified java.util.List overload. */",
                "    public void consume(java.util.List<String> value) {}",
                "}");

        CompilationUnit listCu = extractor.parse(listSource).compilationUnit().get();
        TypeDeclaration<?> listType = extractor
                .findTypeDeclaration(listCu, MatcherShadowedListFixture.class.getName()).get();

        assertMatchedJavadoc(listCu, listType,
                MatcherShadowedListFixture.class.getMethod("consume", java.awt.List.class),
                "Imported java.awt.List overload.");
        assertMatchedJavadoc(listCu, listType,
                MatcherShadowedListFixture.class.getMethod("consume", java.util.List.class),
                "Fully-qualified java.util.List overload.");

        String mapSource = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "import org.evosuite.llm.postprocess.MatcherShadowHolder.Map;",
                "public abstract class MatcherShadowedMapFixture implements java.util.Map<String, String> {",
                "    /** Imported Map.Entry overload. */",
                "    public void handle(Map.Entry value) {}",
                "    /** Fully-qualified java.util.Map.Entry overload. */",
                "    public void handle(java.util.Map.Entry<String, String> value) {}",
                "    /** Inherited unqualified Entry from java.util.Map. */",
                "    public void handleInherited(Entry<String, String> value) {}",
                "}");

        CompilationUnit mapCu = extractor.parse(mapSource).compilationUnit().get();
        TypeDeclaration<?> mapType = extractor
                .findTypeDeclaration(mapCu, MatcherShadowedMapFixture.class.getName()).get();

        assertMatchedJavadoc(mapCu, mapType,
                MatcherShadowedMapFixture.class.getMethod("handle", MatcherShadowHolder.Map.Entry.class),
                "Imported Map.Entry overload.");
        assertMatchedJavadoc(mapCu, mapType,
                MatcherShadowedMapFixture.class.getMethod("handle", java.util.Map.Entry.class),
                "Fully-qualified java.util.Map.Entry overload.");
        assertMatchedJavadoc(mapCu, mapType,
                MatcherShadowedMapFixture.class.getMethod("handleInherited", java.util.Map.Entry.class),
                "Inherited unqualified Entry from java.util.Map.");
    }

    @Test
    void matchesSubclassQualifiedInheritedNestedTypeAndRespectsHiddenNestedType() throws Exception {
        String inheritedSource = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "public class MatcherQualifiedInheritedSubFixture extends MatcherInheritedBaseFixture {",
                "    /** Qualified via subclass name. */",
                "    public int consumeQualified(MatcherQualifiedInheritedSubFixture.Token token) { return 1; }",
                "}");
        CompilationUnit inheritedCu = extractor.parse(inheritedSource).compilationUnit().get();
        TypeDeclaration<?> inheritedType = extractor
                .findTypeDeclaration(inheritedCu, MatcherQualifiedInheritedSubFixture.class.getName()).get();

        assertMatchedJavadoc(inheritedCu, inheritedType,
                MatcherQualifiedInheritedSubFixture.class.getMethod(
                        "consumeQualified", MatcherInheritedBaseFixture.Token.class),
                "Qualified via subclass name.");

        String hidingSource = String.join("\n",
                "package org.evosuite.llm.postprocess;",
                "public class MatcherHidingSubFixture extends MatcherInheritedBaseFixture {",
                "    public static class Token {}",
                "    /** Subclass hidden Token overload. */",
                "    public int consume(MatcherHidingSubFixture.Token token) { return 1; }",
                "    /** Base Token overload. */",
                "    public int consume(MatcherInheritedBaseFixture.Token token) { return 2; }",
                "}");
        CompilationUnit hidingCu = extractor.parse(hidingSource).compilationUnit().get();
        TypeDeclaration<?> hidingType = extractor
                .findTypeDeclaration(hidingCu, MatcherHidingSubFixture.class.getName()).get();

        assertMatchedJavadoc(hidingCu, hidingType,
                MatcherHidingSubFixture.class.getMethod("consume", MatcherHidingSubFixture.Token.class),
                "Subclass hidden Token overload.");
        assertMatchedJavadoc(hidingCu, hidingType,
                MatcherHidingSubFixture.class.getMethod("consume", MatcherInheritedBaseFixture.Token.class),
                "Base Token overload.");
    }

    private void assertMatchedJavadoc(CompilationUnit cu,
                                      TypeDeclaration<?> type,
                                      Method method,
                                      String expectedJavadoc) {
        SignatureMatch match = matcher.matchMethod(cu, type, method);
        assertEquals(MatchStatus.MATCHED, match.status(), "Expected MATCHED for " + method + ": " + match.detail());
        assertTrue(match.declaration().isPresent());
        assertEquals(expectedJavadoc, extractor.extractMemberJavadoc(match.declaration().get()).orElse(""));
    }
}

class MatcherOverloadFixture {
    public void compute(int a) {
    }

    public void compute(int a, double b) {
    }

    public void compute(int[] a) {
    }

    public void compute(int[][] a) {
    }

    public void record(Date when) {
    }

    public void record(java.sql.Date when) {
    }

    public void inspect(List<String> items, Map.Entry<String, Integer> entry) {
    }

    public void tag(String prefix, String... labels) {
    }

    public void tagMatrix(String[]... rows) {
    }
}

class MatcherGenericFixture<T extends Number> {
    public <X extends CharSequence> MatcherGenericFixture(X initial) {
    }

    public void acceptClassType(T value) {
    }

    public static <T> void acceptStaticType(T value) {
    }

    public <T> void acceptShadowedType(T value) {
    }

    public <A extends CharSequence, B extends A> void acceptChained(B value) {
    }

    public void acceptArray(T[] values) {
    }

    public <U> void acceptVarargs(U... values) {
    }

    public class NonStaticInner {
        public void acceptOuterType(T value) {
        }
    }
}

class MatcherConstructorFixture {
    public class ImplicitInner {
    }

    public class ExplicitInner {
        public ExplicitInner() {
        }

        public ExplicitInner(String label) {
        }
    }

    public static class StaticNested {
        public StaticNested(int count) {
        }
    }

    public enum Mode {
        FAST(1),
        SLOW(2);

        Mode(int weight) {
        }
    }
}

class MatcherInheritedBaseFixture {
    public static class Token {
    }
}

class MatcherInheritedSubFixture extends MatcherInheritedBaseFixture {
    public MatcherInheritedSubFixture() {
    }

    public int consume(Token token) {
        return 1;
    }
}

class MatcherShadowHolder {
    public static class Map {
        public static class Entry {
        }
    }
}

abstract class MatcherShadowedListFixture implements java.util.List<String> {
    public void consume(java.awt.List value) {
    }

    public void consume(java.util.List<String> value) {
    }
}

abstract class MatcherShadowedMapFixture implements java.util.Map<String, String> {
    public void handle(MatcherShadowHolder.Map.Entry value) {
    }

    public void handle(java.util.Map.Entry<String, String> value) {
    }

    public void handleInherited(java.util.Map.Entry<String, String> value) {
    }
}

class MatcherQualifiedInheritedSubFixture extends MatcherInheritedBaseFixture {
    public int consumeQualified(MatcherQualifiedInheritedSubFixture.Token token) {
        return 1;
    }
}

class MatcherHidingSubFixture extends MatcherInheritedBaseFixture {
    public static class Token {
    }

    public int consume(MatcherHidingSubFixture.Token token) {
        return 1;
    }

    public int consume(MatcherInheritedBaseFixture.Token token) {
        return 2;
    }
}
