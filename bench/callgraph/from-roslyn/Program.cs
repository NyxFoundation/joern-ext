// Turn Roslyn's own resolution into the TSV that compare.py reads.
//
//   dotnet run --project bench/callgraph/from-roslyn -- <source dir> <reference assembly dir> > cg-cs.tsv
//
// For every call the semantic model is asked which method it binds to, which is the answer the
// compiler uses to emit the program. Only calls that land in the analysed sources are kept: a call
// into the framework has no counterpart in a CPG built from this project alone.
//
// Names are rebuilt in csharpsrc2cpg's shape, `Namespace.Type.Method:ReturnType(ParamTypes)`, so a
// lookup is a string match. A compilation is built straight from the files and the reference
// assemblies rather than through MSBuild: symbol resolution does not need a project system, and not
// needing one keeps this runnable anywhere the SDK is.
using Microsoft.CodeAnalysis;
using Microsoft.CodeAnalysis.CSharp;
using Microsoft.CodeAnalysis.CSharp.Syntax;

var sourceDir = args[0];
var referenceDir = args[1];

var trees = Directory
    .EnumerateFiles(sourceDir, "*.cs", SearchOption.AllDirectories)
    .Select(path => CSharpSyntaxTree.ParseText(File.ReadAllText(path), path: path))
    .ToList();

var references = Directory
    .EnumerateFiles(referenceDir, "*.dll")
    .Select(path => (MetadataReference)MetadataReference.CreateFromFile(path));

var compilation = CSharpCompilation.Create(
    "oracle",
    trees,
    references,
    new CSharpCompilationOptions(OutputKind.DynamicallyLinkedLibrary));

// The types the analysed sources declare; a call to anything else is out of the comparison.
var declared = new HashSet<string>(
    trees.SelectMany(tree => tree.GetRoot().DescendantNodes().OfType<BaseTypeDeclarationSyntax>())
         .Select(node => compilation.GetSemanticModel(node.SyntaxTree).GetDeclaredSymbol(node))
         .Where(symbol => symbol is not null)
         .Select(symbol => symbol!.ToDisplayString()));

// `string` and `string?` are how C# writes it; `System.String` is how the CPG does. Generic arguments
// are dropped because the frontend drops them too -- `KeyValuePair`, not `KeyValuePair<K,V>`.
var shape = new SymbolDisplayFormat(
    globalNamespaceStyle: SymbolDisplayGlobalNamespaceStyle.Omitted,
    typeQualificationStyle: SymbolDisplayTypeQualificationStyle.NameAndContainingTypesAndNamespaces,
    genericsOptions: SymbolDisplayGenericsOptions.None);

// `int?` is Nullable<int> and displays with the question mark; the CPG writes the underlying type.
string TypeName(ITypeSymbol type) => type.ToDisplayString(shape).TrimEnd('?');

string FullName(IMethodSymbol method)
{
    var owner = method.ContainingType.ToDisplayString(shape);
    if (method.MethodKind == MethodKind.Constructor) return $"{owner}.<init>";
    var parameters = method.Parameters.Select(p => TypeName(p.Type)).ToList();
    // The CPG counts the receiver of an instance property accessor as a parameter, as `get_TokenType:
    // JsonToken(JsonReader)`, so the oracle has to as well. An extension method already carries its
    // receiver as a parameter once it is read unreduced -- see the call site.
    if (!method.IsStatic && method.AssociatedSymbol is IPropertySymbol) parameters.Insert(0, owner);
    return $"{owner}.{method.Name}:{TypeName(method.ReturnType)}({string.Join(",", parameters)})";
}

/// The method or property accessor a node sits in.
string? Enclosing(SyntaxNode node, SemanticModel model)
{
    for (var current = node.Parent; current is not null; current = current.Parent)
    {
        if (current is BaseMethodDeclarationSyntax or AccessorDeclarationSyntax)
        {
            if (model.GetDeclaredSymbol(current) is IMethodSymbol symbol) return FullName(symbol);
            return null;
        }
    }
    return null;
}

var edges = new SortedSet<string>();
foreach (var tree in trees)
{
    var model = compilation.GetSemanticModel(tree);
    foreach (var node in tree.GetRoot().DescendantNodes())
    {
        IMethodSymbol? target = node switch
        {
            InvocationExpressionSyntax or ObjectCreationExpressionSyntax =>
                model.GetSymbolInfo(node).Symbol as IMethodSymbol,
            // csharpsrc2cpg models a property read as a call to `get_X`, so the oracle has to as well
            MemberAccessExpressionSyntax member when model.GetSymbolInfo(member).Symbol is IPropertySymbol property =>
                property.GetMethod,
            _ => null,
        };
        if (target is null) continue;
        if (!declared.Contains((target.ReducedFrom ?? target).ContainingType.ToDisplayString())) continue;
        var caller = Enclosing(node, model);
        if (caller is null) continue;
        // `s.FormatWith(..)` on an extension method gives the reduced symbol, whose parameters leave out
        // the receiver; the CPG names the static method it really is.
        var declaration = (target.ReducedFrom ?? target).OriginalDefinition;
        edges.Add($"{caller}\t{FullName(declaration)}");
    }
}
foreach (var edge in edges) Console.WriteLine(edge);
