package org.evosuite.llm.postprocess;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.PackageDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.TypeParameter;
import org.evosuite.testcase.statements.ConstructorStatement;
import org.evosuite.testcase.statements.MethodStatement;
import org.evosuite.testcase.statements.Statement;
import org.evosuite.utils.generic.GenericConstructor;
import org.evosuite.utils.generic.GenericMethod;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class MemberSignatureMatcher {

    public enum MatchStatus {
        MATCHED,
        IMPLICIT_DEFAULT_CONSTRUCTOR,
        NOT_FOUND,
        AMBIGUOUS
    }

    /** Matches a method or constructor statement against its source declaration in the declaring type. */
    public SignatureMatch matchStatement(CompilationUnit compilationUnit,
                                         TypeDeclaration<?> declaringType,
                                         Statement statement) {
        if (statement instanceof MethodStatement) {
            GenericMethod genericMethod = ((MethodStatement) statement).getMethod();
            if (genericMethod == null || genericMethod.getMethod() == null) {
                return SignatureMatch.notFound("Method statement has no underlying reflection method");
            }
            return matchMethod(compilationUnit, declaringType, genericMethod.getMethod());
        }
        if (statement instanceof ConstructorStatement) {
            GenericConstructor genericConstructor = ((ConstructorStatement) statement).getConstructor();
            if (genericConstructor == null || genericConstructor.getConstructor() == null) {
                return SignatureMatch.notFound("Constructor statement has no underlying reflection constructor");
            }
            return matchConstructor(compilationUnit, declaringType, genericConstructor.getConstructor());
        }
        return SignatureMatch.notFound("Statement is not a method or constructor call");
    }

    /** Matches a reflection method against its declaration inside the given AST type declaration. */
    public SignatureMatch matchMethod(CompilationUnit compilationUnit,
                                      TypeDeclaration<?> declaringType,
                                      Method method) {
        if (compilationUnit == null || declaringType == null || method == null) {
            return SignatureMatch.notFound("Compilation unit, declaring type, and method must be non-null");
        }
        List<MethodDeclaration> candidates = declaringType.getMethodsByName(method.getName());
        if (candidates.isEmpty()) {
            return SignatureMatch.notFound("No method named " + method.getName() + " declared in "
                    + declaringType.getNameAsString());
        }
        Class<?>[] expectedParams = method.getParameterTypes();
        return selectBestMatch(
                compilationUnit,
                declaringType,
                method.getDeclaringClass(),
                candidates,
                expectedParams,
                method.isVarArgs(),
                method.getName());
    }

    /** Matches a reflection constructor against its declaration inside the given AST type declaration. */
    public SignatureMatch matchConstructor(CompilationUnit compilationUnit,
                                           TypeDeclaration<?> declaringType,
                                           Constructor<?> constructor) {
        if (compilationUnit == null || declaringType == null || constructor == null) {
            return SignatureMatch.notFound("Compilation unit, declaring type, and constructor must be non-null");
        }
        Class<?>[] expectedParams = normalizeConstructorParameters(constructor);
        List<ConstructorDeclaration> candidates = declaringType.getConstructors();
        if (candidates.isEmpty()) {
            if (expectedParams.length == 0 && !constructor.isVarArgs()) {
                return SignatureMatch.implicitDefaultConstructor();
            }
            return SignatureMatch.notFound("No explicit constructor declared in " + declaringType.getNameAsString());
        }
        return selectBestMatch(
                compilationUnit,
                declaringType,
                constructor.getDeclaringClass(),
                candidates,
                expectedParams,
                constructor.isVarArgs(),
                declaringType.getNameAsString());
    }

    private SignatureMatch selectBestMatch(CompilationUnit compilationUnit,
                                           TypeDeclaration<?> declaringType,
                                           Class<?> declaringClass,
                                           List<? extends CallableDeclaration<?>> candidates,
                                           Class<?>[] expectedParams,
                                           boolean reflectionVarArgs,
                                           String memberName) {
        ImportIndex imports = ImportIndex.from(compilationUnit);
        VisibleTypeScope visibleScope = collectVisibleTypeScope(declaringClass);
        List<CallableDeclaration<?>> exactMatches = new ArrayList<>();
        List<CallableDeclaration<?>> fallbackMatches = new ArrayList<>();

        for (CallableDeclaration<?> candidate : candidates) {
            MatchQuality quality = evaluateCandidate(
                    candidate,
                    declaringType,
                    imports,
                    visibleScope,
                    expectedParams,
                    reflectionVarArgs);
            if (quality == MatchQuality.EXACT) {
                exactMatches.add(candidate);
            } else if (quality == MatchQuality.WILDCARD) {
                fallbackMatches.add(candidate);
            }
        }

        if (exactMatches.size() == 1) {
            return SignatureMatch.matched(exactMatches.get(0));
        }
        if (exactMatches.size() > 1) {
            return SignatureMatch.ambiguous("Multiple declarations match " + memberName
                    + " (" + exactMatches.size() + " exact matches)");
        }
        if (fallbackMatches.size() == 1) {
            return SignatureMatch.matched(fallbackMatches.get(0));
        }
        if (fallbackMatches.size() > 1) {
            return SignatureMatch.ambiguous("Multiple declarations match " + memberName
                    + " (" + fallbackMatches.size() + " wildcard matches)");
        }
        return SignatureMatch.notFound("No declaration matches signature of " + memberName);
    }

    private MatchQuality evaluateCandidate(CallableDeclaration<?> candidate,
                                           TypeDeclaration<?> declaringType,
                                           ImportIndex imports,
                                           VisibleTypeScope visibleScope,
                                           Class<?>[] expectedParams,
                                           boolean reflectionVarArgs) {
        NodeList<Parameter> astParams = candidate.getParameters();
        if (astParams.size() != expectedParams.length) {
            return MatchQuality.NONE;
        }
        boolean astVarArgs = !astParams.isEmpty() && astParams.get(astParams.size() - 1).isVarArgs();
        if (astVarArgs != reflectionVarArgs) {
            return MatchQuality.NONE;
        }
        Map<String, TypeParameter> typeParameters = collectInScopeTypeParameters(declaringType, candidate);
        MatchQuality overall = MatchQuality.EXACT;
        for (int i = 0; i < expectedParams.length; i++) {
            MatchQuality paramQuality = matchParameter(
                    astParams.get(i),
                    expectedParams[i],
                    typeParameters,
                    imports,
                    visibleScope);
            if (paramQuality == MatchQuality.NONE) {
                return MatchQuality.NONE;
            }
            if (paramQuality == MatchQuality.WILDCARD) {
                overall = MatchQuality.WILDCARD;
            }
        }
        return overall;
    }

    private MatchQuality matchParameter(Parameter astParameter,
                                        Class<?> reflectionType,
                                        Map<String, TypeParameter> typeParameters,
                                        ImportIndex imports,
                                        VisibleTypeScope visibleScope) {
        int refDims = 0;
        Class<?> refComponent = reflectionType;
        while (refComponent.isArray()) {
            refDims++;
            refComponent = refComponent.getComponentType();
        }

        ErasedAstType astType = eraseAstType(astParameter.getType(), astParameter.isVarArgs(), typeParameters);
        if (astType == null || astType.arrayDimensions != refDims) {
            return MatchQuality.NONE;
        }

        if (refComponent.isPrimitive()) {
            return astType.primitive && refComponent.getName().equals(astType.name)
                    ? MatchQuality.EXACT
                    : MatchQuality.NONE;
        }
        if (astType.primitive) {
            return MatchQuality.NONE;
        }
        return matchReferenceType(astType.name, refComponent, imports, visibleScope);
    }

    private MatchQuality matchReferenceType(String astName,
                                            Class<?> refComponent,
                                            ImportIndex imports,
                                            VisibleTypeScope visibleScope) {
        String binaryName = refComponent.getName();
        String canonicalName = canonicalClassName(refComponent);
        if (astName.equals(canonicalName) || astName.equals(binaryName)) {
            return MatchQuality.EXACT;
        }

        if (matchesVisibleMemberOrEnclosingType(astName, refComponent, visibleScope)) {
            return MatchQuality.EXACT;
        }

        int firstDot = astName.indexOf('.');
        String head = firstDot >= 0 ? astName.substring(0, firstDot) : astName;
        String tail = firstDot >= 0 ? astName.substring(firstDot) : "";

        String importedPrefix = imports.singleTypeImports.get(head);
        if (importedPrefix != null) {
            String resolved = importedPrefix + tail;
            return resolved.equals(canonicalName) ? MatchQuality.EXACT : MatchQuality.NONE;
        }

        String samePackageCandidate = imports.packageName.isEmpty()
                ? astName
                : imports.packageName + "." + astName;
        if (samePackageCandidate.equals(canonicalName)) {
            return MatchQuality.EXACT;
        }

        String staticImportedPrefix = imports.staticSingleImports.get(head);
        if (staticImportedPrefix != null && (staticImportedPrefix + tail).equals(canonicalName)) {
            return MatchQuality.EXACT;
        }

        String javaLangCandidate = "java.lang." + astName;
        if (javaLangCandidate.equals(canonicalName)) {
            return MatchQuality.EXACT;
        }

        for (String wildcardPrefix : imports.wildcardPrefixes) {
            String candidate = wildcardPrefix + "." + astName;
            if (candidate.equals(canonicalName)) {
                return MatchQuality.WILDCARD;
            }
        }
        return MatchQuality.NONE;
    }

    private static boolean matchesVisibleMemberOrEnclosingType(String astName,
                                                               Class<?> refComponent,
                                                               VisibleTypeScope visibleScope) {
        if (visibleScope.enclosingTypes.contains(refComponent) && astName.equals(refComponent.getSimpleName())) {
            return true;
        }
        StringBuilder suffix = new StringBuilder(refComponent.getSimpleName());
        Class<?> member = refComponent;
        Class<?> owner = refComponent.getDeclaringClass();
        while (owner != null) {
            if (visibleScope.enclosingTypes.contains(owner)) {
                if (astName.equals(suffix.toString())) {
                    return true;
                }
                if (astName.equals(owner.getSimpleName() + "." + suffix)) {
                    return true;
                }
            } else if (visibleScope.inheritedSupertypes.contains(owner)) {
                String suffixName = suffix.toString();
                for (Class<?> enclosing : visibleScope.enclosingTypes) {
                    if (owner.isAssignableFrom(enclosing)
                            && !isNestedTypeHiddenInSubtype(enclosing, owner, member.getSimpleName())
                            && (astName.equals(suffixName)
                                    || astName.equals(enclosing.getSimpleName() + "." + suffixName))) {
                        return true;
                    }
                }
            }
            suffix.insert(0, owner.getSimpleName() + ".");
            member = owner;
            owner = owner.getDeclaringClass();
        }
        return false;
    }

    private static boolean isNestedTypeHiddenInSubtype(Class<?> subtype,
                                                       Class<?> supertype,
                                                       String nestedSimpleName) {
        Set<Class<?>> visited = new HashSet<>();
        Deque<Class<?>> queue = new ArrayDeque<>();
        visited.add(subtype);
        queue.add(subtype);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            if (current == supertype || !supertype.isAssignableFrom(current)) {
                continue;
            }
            for (Class<?> declared : current.getDeclaredClasses()) {
                if (nestedSimpleName.equals(declared.getSimpleName())) {
                    return true;
                }
            }
            Class<?> superClass = current.getSuperclass();
            if (superClass != null && visited.add(superClass)) {
                queue.add(superClass);
            }
            for (Class<?> iface : current.getInterfaces()) {
                if (iface != null && visited.add(iface)) {
                    queue.add(iface);
                }
            }
        }
        return false;
    }

    private static VisibleTypeScope collectVisibleTypeScope(Class<?> declaringClass) {
        Set<Class<?>> enclosingTypes = new LinkedHashSet<>();
        Set<Class<?>> inheritedSupertypes = new LinkedHashSet<>();
        Set<Class<?>> visited = new LinkedHashSet<>();
        Deque<Class<?>> queue = new ArrayDeque<>();
        Class<?> enclosing = declaringClass;
        while (enclosing != null) {
            if (enclosingTypes.add(enclosing)) {
                visited.add(enclosing);
                queue.add(enclosing);
            }
            enclosing = enclosing.getEnclosingClass();
        }
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            Class<?> superClass = current.getSuperclass();
            if (superClass != null && visited.add(superClass)) {
                inheritedSupertypes.add(superClass);
                queue.add(superClass);
            }
            for (Class<?> iface : current.getInterfaces()) {
                if (iface != null && visited.add(iface)) {
                    inheritedSupertypes.add(iface);
                    queue.add(iface);
                }
            }
        }
        return new VisibleTypeScope(enclosingTypes, inheritedSupertypes);
    }

    private static final class VisibleTypeScope {
        private final Set<Class<?>> enclosingTypes;
        private final Set<Class<?>> inheritedSupertypes;

        private VisibleTypeScope(Set<Class<?>> enclosingTypes, Set<Class<?>> inheritedSupertypes) {
            this.enclosingTypes = enclosingTypes;
            this.inheritedSupertypes = inheritedSupertypes;
        }
    }

    private static ErasedAstType eraseAstType(Type type,
                                              boolean isVarArgs,
                                              Map<String, TypeParameter> typeParameters) {
        return eraseAstType(type, isVarArgs ? 1 : 0, typeParameters, new HashSet<String>());
    }

    private static ErasedAstType eraseAstType(Type type,
                                              int extraDims,
                                              Map<String, TypeParameter> typeParameters,
                                              Set<String> visitedTypeVars) {
        if (type == null) {
            return null;
        }
        int dims = extraDims;
        Type current = type;
        while (current.isArrayType()) {
            dims++;
            current = current.asArrayType().getComponentType();
        }
        if (current.isPrimitiveType()) {
            return new ErasedAstType(current.asPrimitiveType().asString(), dims, true);
        }
        if (!current.isClassOrInterfaceType()) {
            return null;
        }
        ClassOrInterfaceType classType = current.asClassOrInterfaceType();
        if (!classType.getScope().isPresent() && !classType.getTypeArguments().isPresent()) {
            String simpleName = classType.getNameAsString();
            TypeParameter typeParameter = typeParameters.get(simpleName);
            if (typeParameter != null) {
                if (!visitedTypeVars.add(simpleName)) {
                    return new ErasedAstType("java.lang.Object", dims, false);
                }
                NodeList<ClassOrInterfaceType> bounds = typeParameter.getTypeBound();
                if (bounds.isEmpty()) {
                    return new ErasedAstType("java.lang.Object", dims, false);
                }
                return eraseAstType(bounds.get(0), dims, typeParameters, visitedTypeVars);
            }
        }
        return new ErasedAstType(erasedClassTypeName(classType), dims, false);
    }

    private static String erasedClassTypeName(ClassOrInterfaceType classType) {
        if (!classType.getScope().isPresent()) {
            return classType.getNameAsString();
        }
        return erasedClassTypeName(classType.getScope().get()) + "." + classType.getNameAsString();
    }

    private static Map<String, TypeParameter> collectInScopeTypeParameters(TypeDeclaration<?> declaringType,
                                                                           CallableDeclaration<?> callable) {
        Map<String, TypeParameter> resolved = new LinkedHashMap<>();
        boolean isStaticMethod = callable instanceof MethodDeclaration && callable.isStatic();
        if (!isStaticMethod) {
            List<TypeDeclaration<?>> accessibleTypes = accessibleEnclosingTypesForTypeParams(declaringType);
            for (TypeDeclaration<?> type : accessibleTypes) {
                if (type instanceof ClassOrInterfaceDeclaration) {
                    for (TypeParameter tp : ((ClassOrInterfaceDeclaration) type).getTypeParameters()) {
                        resolved.put(tp.getNameAsString(), tp);
                    }
                }
            }
        }
        for (TypeParameter tp : callable.getTypeParameters()) {
            resolved.put(tp.getNameAsString(), tp);
        }
        return resolved;
    }

    private static List<TypeDeclaration<?>> accessibleEnclosingTypesForTypeParams(TypeDeclaration<?> declaringType) {
        List<TypeDeclaration<?>> chain = new ArrayList<>();
        TypeDeclaration<?> current = declaringType;
        while (current != null) {
            chain.add(current);
            if (isStaticallyScopedNestedType(current)) {
                break;
            }
            current = parentTypeDeclaration(current);
        }
        Collections.reverse(chain);
        return chain;
    }

    private static boolean isStaticallyScopedNestedType(TypeDeclaration<?> type) {
        if (type.isStatic()) {
            return true;
        }
        if (type instanceof ClassOrInterfaceDeclaration) {
            if (((ClassOrInterfaceDeclaration) type).isInterface()) {
                return true;
            }
            TypeDeclaration<?> parent = parentTypeDeclaration(type);
            return parent instanceof ClassOrInterfaceDeclaration
                    && ((ClassOrInterfaceDeclaration) parent).isInterface();
        }
        return true;
    }

    private static TypeDeclaration<?> parentTypeDeclaration(TypeDeclaration<?> type) {
        Node current = type.getParentNode().orElse(null);
        while (current != null) {
            if (current instanceof TypeDeclaration<?>) {
                return (TypeDeclaration<?>) current;
            }
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    private static Class<?>[] normalizeConstructorParameters(Constructor<?> constructor) {
        Class<?>[] raw = constructor.getParameterTypes();
        Class<?> declaringClass = constructor.getDeclaringClass();
        if (declaringClass.isEnum()) {
            if (raw.length >= 2 && raw[0] == String.class && raw[1] == int.class) {
                return slice(raw, 2);
            }
            return raw;
        }
        Class<?> enclosingClass = declaringClass.getEnclosingClass();
        if (enclosingClass != null
                && !Modifier.isStatic(declaringClass.getModifiers())
                && !declaringClass.isInterface()
                && raw.length > 0
                && raw[0].equals(enclosingClass)) {
            return slice(raw, 1);
        }
        return raw;
    }

    private static Class<?>[] slice(Class<?>[] source, int startIndex) {
        Class<?>[] copy = new Class<?>[source.length - startIndex];
        System.arraycopy(source, startIndex, copy, 0, copy.length);
        return copy;
    }

    private static String canonicalClassName(Class<?> clazz) {
        String canonical = clazz.getCanonicalName();
        if (canonical != null && !canonical.isEmpty()) {
            return canonical;
        }
        return clazz.getName().replace('$', '.');
    }

    private enum MatchQuality {
        NONE,
        WILDCARD,
        EXACT
    }

    private static final class ErasedAstType {
        private final String name;
        private final int arrayDimensions;
        private final boolean primitive;

        private ErasedAstType(String name, int arrayDimensions, boolean primitive) {
            this.name = name;
            this.arrayDimensions = arrayDimensions;
            this.primitive = primitive;
        }
    }

    private static final class ImportIndex {
        private final String packageName;
        private final Map<String, String> singleTypeImports;
        private final Map<String, String> staticSingleImports;
        private final List<String> wildcardPrefixes;

        private ImportIndex(String packageName,
                            Map<String, String> singleTypeImports,
                            Map<String, String> staticSingleImports,
                            List<String> wildcardPrefixes) {
            this.packageName = packageName;
            this.singleTypeImports = singleTypeImports;
            this.staticSingleImports = staticSingleImports;
            this.wildcardPrefixes = wildcardPrefixes;
        }

        private static ImportIndex from(CompilationUnit compilationUnit) {
            String pkg = compilationUnit.getPackageDeclaration()
                    .map(PackageDeclaration::getNameAsString)
                    .orElse("");
            Map<String, String> singleTypes = new HashMap<>();
            Map<String, String> staticSingles = new HashMap<>();
            List<String> wildcards = new ArrayList<>();
            for (ImportDeclaration imp : compilationUnit.getImports()) {
                String name = imp.getNameAsString();
                if (imp.isAsterisk()) {
                    wildcards.add(name);
                } else {
                    int lastDot = name.lastIndexOf('.');
                    String simple = lastDot >= 0 ? name.substring(lastDot + 1) : name;
                    if (imp.isStatic()) {
                        staticSingles.put(simple, name);
                    } else {
                        singleTypes.put(simple, name);
                    }
                }
            }
            return new ImportIndex(pkg, singleTypes, staticSingles, wildcards);
        }
    }

    public static final class SignatureMatch {
        private final MatchStatus status;
        private final CallableDeclaration<?> declaration;
        private final String detail;

        private SignatureMatch(MatchStatus status, CallableDeclaration<?> declaration, String detail) {
            this.status = status;
            this.declaration = declaration;
            this.detail = detail == null ? "" : detail;
        }

        public static SignatureMatch matched(CallableDeclaration<?> declaration) {
            return new SignatureMatch(MatchStatus.MATCHED, declaration, "");
        }

        public static SignatureMatch implicitDefaultConstructor() {
            return new SignatureMatch(MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR, null, "");
        }

        public static SignatureMatch notFound(String detail) {
            return new SignatureMatch(MatchStatus.NOT_FOUND, null, detail);
        }

        public static SignatureMatch ambiguous(String detail) {
            return new SignatureMatch(MatchStatus.AMBIGUOUS, null, detail);
        }

        public MatchStatus status() {
            return status;
        }

        public boolean isMatched() {
            return status == MatchStatus.MATCHED;
        }

        public boolean isImplicitDefaultConstructor() {
            return status == MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR;
        }

        public boolean hasDocumentationTarget() {
            return status == MatchStatus.MATCHED || status == MatchStatus.IMPLICIT_DEFAULT_CONSTRUCTOR;
        }

        public Optional<CallableDeclaration<?>> declaration() {
            return Optional.ofNullable(declaration);
        }

        public String detail() {
            return detail;
        }
    }
}
