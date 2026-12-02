/**
 * Turn TypeScript's own resolution into the TSV that compare.py reads.
 *
 *   npm install typescript
 *   node bench/callgraph/from-tsc.cjs <tsconfig.json> <source root> > cg-ts.tsv
 *
 * The checker is asked, for every call, which declaration the callee resolves to -- the same answer
 * the compiler uses to type the program. Only calls that land in the analysed sources are kept: a
 * call into `lib.dom.d.ts` has no counterpart in a CPG built from this project.
 *
 * Names are rebuilt in jssrc2cpg's shape, `<file>::program:<Class>:<method>`, so a lookup is a
 * string match.
 */
const ts = require("typescript");
const path = require("path");

const [configPath, sourceRoot] = process.argv.slice(2);
const config = ts.getParsedCommandLineOfConfigFile(configPath, {}, {
  ...ts.sys,
  onUnRecoverableConfigFileDiagnostic: (d) => { throw new Error(ts.flattenDiagnosticMessageText(d.messageText, "\n")); },
});
const program = ts.createProgram(config.fileNames, config.options);
const checker = program.getTypeChecker();
const root = path.resolve(sourceRoot);

/** The name a declaration contributes to a full name, or null when it contributes none. */
function nameOf(node) {
  if (ts.isClassDeclaration(node) || ts.isClassExpression(node)) return node.name ? node.name.text : null;
  if (ts.isInterfaceDeclaration(node) || ts.isModuleDeclaration(node)) return node.name.text;
  if (ts.isFunctionDeclaration(node)) return node.name ? node.name.text : null;
  if (ts.isMethodDeclaration(node) || ts.isGetAccessor(node) || ts.isSetAccessor(node)) {
    return ts.isIdentifier(node.name) ? node.name.text : null;
  }
  if (ts.isConstructorDeclaration(node)) return "<init>";
  // `static create = (..) => {}` is how a class method is often written; the declaration is a property
  if (ts.isPropertyDeclaration(node) && ts.isIdentifier(node.name)) {
    const init = node.initializer;
    if (init && (ts.isArrowFunction(init) || ts.isFunctionExpression(init))) return node.name.text;
  }
  // `const f = () => ...` and `const f = function () {}` are named by the variable
  if ((ts.isFunctionExpression(node) || ts.isArrowFunction(node)) && node.parent && ts.isVariableDeclaration(node.parent)) {
    return ts.isIdentifier(node.parent.name) ? node.parent.name.text : null;
  }
  if (ts.isVariableDeclaration(node) && ts.isIdentifier(node.name)) {
    const init = node.initializer;
    if (init && (ts.isArrowFunction(init) || ts.isFunctionExpression(init))) return node.name.text;
  }
  return null;
}

function fullName(node) {
  const file = node.getSourceFile();
  if (!file || file.isDeclarationFile) return null;
  const relative = path.relative(root, path.resolve(file.fileName));
  if (relative.startsWith("..")) return null;
  const parts = [];
  for (let current = node; current; current = current.parent) {
    const name = nameOf(current);
    if (name !== null) parts.unshift(name);
  }
  return `${relative}::program${parts.map((p) => `:${p}`).join("")}`;
}

/** The declaration a call's callee resolves to, following aliases the way an import creates them. */
function target(expression) {
  let symbol = checker.getSymbolAtLocation(expression);
  if (!symbol) return null;
  if (symbol.flags & ts.SymbolFlags.Alias) symbol = checker.getAliasedSymbol(symbol);
  const declaration = symbol.valueDeclaration || (symbol.declarations && symbol.declarations[0]);
  return declaration ? fullName(declaration) : null;
}

/** The function, method or file a node sits in. */
function enclosing(node) {
  for (let current = node.parent; current; current = current.parent) {
    if (nameOf(current) !== null || ts.isSourceFile(current)) return fullName(current);
  }
  return null;
}

const edges = new Set();
for (const file of program.getSourceFiles()) {
  if (file.isDeclarationFile) continue;
  if (fullName(file) === null) continue;
  const visit = (node) => {
    if (ts.isCallExpression(node) || ts.isNewExpression(node)) {
      const callee = ts.isPropertyAccessExpression(node.expression) ? node.expression.name : node.expression;
      const to = target(callee);
      const from = enclosing(node);
      if (to && from) edges.add(`${from}\t${to}`);
    }
    ts.forEachChild(node, visit);
  };
  ts.forEachChild(file, visit);
}
for (const edge of [...edges].sort()) console.log(edge);
