// Emits a type stub table for the Go standard library: one line per exported function or method,
// `fullName<TAB>returnType[,returnType...]`, named the way gosrc2cpg names them.
package main

import (
	"fmt"
	"go/types"
	"os"
	"sort"
	"strings"

	"golang.org/x/tools/go/packages"
)

func typeName(t types.Type) string {
	switch u := t.(type) {
	case *types.Pointer:
		return "*" + typeName(u.Elem())
	case *types.Named:
		o := u.Obj()
		if o.Pkg() == nil {
			return o.Name()
		}
		return o.Pkg().Path() + "." + o.Name()
	case *types.Alias:
		return typeName(types.Unalias(t))
	}
	return t.String()
}

func results(sig *types.Signature) string {
	r := sig.Results()
	out := make([]string, r.Len())
	for i := 0; i < r.Len(); i++ {
		out[i] = typeName(r.At(i).Type())
	}
	return strings.Join(out, ",")
}

func main() {
	cfg := &packages.Config{Mode: packages.NeedName | packages.NeedTypes | packages.NeedDeps | packages.NeedImports}
	patterns := os.Args[1:]
	if len(patterns) == 0 {
		patterns = []string{"std"}
	}
	pkgs, err := packages.Load(cfg, patterns...)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	lines := map[string]bool{}
	for _, p := range pkgs {
		if p.Types == nil {
			continue
		}
		scope := p.Types.Scope()
		for _, name := range scope.Names() {
			obj := scope.Lookup(name)
			if !obj.Exported() {
				continue
			}
			switch o := obj.(type) {
			case *types.Func:
				if sig, ok := o.Type().(*types.Signature); ok {
					lines[fmt.Sprintf("%s.%s\t%s", p.PkgPath, o.Name(), results(sig))] = true
				}
			case *types.Var, *types.Const:
				// `base64.RawURLEncoding.DecodeString(..)` starts at a package-level variable
				lines[fmt.Sprintf("%s.%s\t%s", p.PkgPath, obj.Name(), typeName(obj.Type()))] = true
			case *types.TypeName:
				named, ok := o.Type().(*types.Named)
				if !ok {
					continue
				}
				// exported struct fields: `r.URL` is as much a step in a chain as `u.Query()`
				if st, ok := named.Underlying().(*types.Struct); ok {
					for i := 0; i < st.NumFields(); i++ {
						f := st.Field(i)
						if f.Exported() {
							lines[fmt.Sprintf("%s.%s.%s\t%s", p.PkgPath, o.Name(), f.Name(), typeName(f.Type()))] = true
						}
					}
				}
				// the method set of the type and of a pointer to it
				for _, t := range []types.Type{named, types.NewPointer(named)} {
					ms := types.NewMethodSet(t)
					for i := 0; i < ms.Len(); i++ {
						m := ms.At(i).Obj()
						if !m.Exported() {
							continue
						}
						sig, ok := m.Type().(*types.Signature)
						if !ok {
							continue
						}
						// A method reached through an embedded field is in this type's method set but declared on
						// another type, and that other type is where the body is. Record it, so a call can be
						// pointed at code rather than at a name.
						declaredBy := ""
						if recv := m.Type().(*types.Signature).Recv(); recv != nil {
							if owner := typeName(recv.Type()); owner != "" {
								owner = strings.TrimPrefix(owner, "*")
								if owner != p.PkgPath+"."+o.Name() {
									declaredBy = owner
								}
							}
						}
						lines[fmt.Sprintf("%s.%s.%s\t%s\t%s", p.PkgPath, o.Name(), m.Name(), results(sig), declaredBy)] = true
					}
				}
			}
		}
	}
	out := make([]string, 0, len(lines))
	for l := range lines {
		out = append(out, l)
	}
	sort.Strings(out)
	fmt.Println(strings.Join(out, "\n"))
}
