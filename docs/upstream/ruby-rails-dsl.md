# rubysrc2cpg: Rails DSL blocks lose both the superclass and the receiver type

- **Component**: `rubysrc2cpg`
- **Affects**: Joern 4.0.695
- **Severity**: most calls in a Rails migration, form or route file are unresolved, and the class
- **Filed**: [joernio/joern#6597](https://github.com/joernio/joern/issues/6597)
  hierarchy that would identify a model or a controller is absent.

Two separate gaps, found together on `railsgoat` (f5951f1).

## 1. A generic superclass is dropped, with a warning

```ruby
class CreateUsers < ActiveRecord::Migration[7.0]
end
```

rubysrc2cpg logs, twice per file:

```
WARN AstCreator  Base class names of type class ...RubyIntermediateAst$IndexAccess
                 are not supported yet: ActiveRecord::Migration[7.0] (m.rb), returning string as-is
```

`ActiveRecord::Migration[7.0]` is an index access on a constant, which is how every Rails migration
since Rails 5 declares its superclass, and how `ActiveRecord::Base` subclasses are often written in
generated code. The inheritance edge is lost, so a query cannot ask "which classes are models".

## 2. A block parameter has no type, so every DSL call on it is unresolved

```ruby
class CreateUsers < ActiveRecord::Migration[7.0]
  def change
    create_table :users do |t|
      t.string :email
      t.datetime :last_login
      t.timestamps
    end
  end
end
```

```
string       -> <unknownFullName>        [t.string :email]
datetime     -> <unknownFullName>        [t.datetime :last_login]
create_table -> <unknownFullName>        [create_table :users]
PARAMS: ... t:ANY ...
```

The block parameter `t` is typed `ANY`, so `t.string` cannot resolve. This is expected when the
yielding method lives in a gem that was not ingested, and it is the main reason Ruby resolution is
low on a Rails codebase: on railsgoat the largest unresolved groups are `initialize` (34),
`datetime` (22), `string` (21), `integer` (17), `text_field` (12), `label` (11), `password_field`
(6) — that is the migration DSL and the form-builder DSL, nothing else.

## 3. A no-argument DSL call becomes a field access, not a call

In the same snippet, `t.timestamps` produces only an `<operator>.fieldAccess` and **no call node**,
while `t.string :email` produces a call. Ruby has no field access syntax distinct from a method call,
so a bare `t.timestamps` is a method call and should be a call node. As it stands a query that
enumerates calls silently misses every no-argument method call in the language.

Point 3 is the one that looks like a plain defect. Points 1 and 2 are modelling gaps where a fix
needs a decision about how far to go.

## Suggested fix

1. Handle `IndexAccess` in the base-class name resolution, at least by taking the constant part
   (`ActiveRecord::Migration`) and discarding the index.
2. Type a block parameter from the yielding method when that method is known, and consider shipping
   type stubs for the handful of Rails DSL builders, the way other frontends ship stubs.
3. Emit a call node for a receiver-and-name expression with no arguments, since that is a method call
   in Ruby.
