# joern-parse passes `--frontend-args` to the post-processing passes, which then fail

- **Component**: `joern-cli` — `JoernParse.applyDefaultOverlays`
- **Affects**: Joern 4.0.695
- **Severity**: `joern-parse` cannot be used with any frontend argument on languages whose
- **Filed**: [joernio/joern#6595](https://github.com/joernio/joern/issues/6595)
- **Outcome**: confirmed and **fixed upstream** in
  [#6600](https://github.com/joernio/joern/pull/6600), merged 2026-11-30. Not yet in a release.
  post-processing layer parses a config, PHP among them.

## What happens

`JoernParse` forwards the arguments after `--frontend-args` to the frontend, correctly, and then
hands the *same* argument list to `CpgGenerator.applyPostProcessingPasses`. For PHP that reaches
`PhpCpgGenerator.setKnownTypesConfig`, which parses them as an `XTypeStubsParserConfig` and throws on
anything it does not recognise.

## Reproduction

```console
$ printf '<?php\nfunction f($x){ echo $x; }\n' > /tmp/php/a.php
$ joern-parse --language PHP --output /tmp/php/out.bin /tmp/php \
    --frontend-args --exclude-regex 'vendor/.*'
```

The frontend itself succeeds. Then:

```
[+] Applying default overlays
Warning: Unknown option --exclude-regex
Warning: Unknown argument 'vendor/.*'
Error: Unknown option --exclude-regex
Error: Unknown argument 'vendor/.*'
Usage:  [options]

java.lang.RuntimeException: unable to parse XTypeStubsParserConfig from commandline arguments --exclude-regex vendor/.*
	at io.joern.console.cpgcreation.PhpCpgGenerator.setKnownTypesConfig$lzyINIT1(PhpCpgGenerator.scala:22)
	at io.joern.console.cpgcreation.PhpCpgGenerator.postProcessingLayer(PhpCpgGenerator.scala:37)
	at io.joern.console.cpgcreation.CpgGenerator.applyPostProcessingPasses(CpgGenerator.scala:65)
	at io.joern.joerncli.JoernParse$.applyDefaultOverlays$$anonfun$1(JoernParse.scala:167)
```

The same command without `--frontend-args` completes and writes the graph, so the frontend arguments
are the only difference.

`--exclude-regex` is not special: any frontend option reproduces it, because the post-processing
config shares no options with the frontend config.

## How it was actually fixed

Not by splitting the argument lists, which is what the report suggested. The maintainer kept one list
and made `PhpCpgGenerator`'s parse lenient instead, because the frontend and the post-processing
layer genuinely share some options (`--type-stubs-file`, the type-recovery flags) and the generator
needs to read them from the same place. Every other post-processing config was already lenient, so
PHP was the only affected frontend.

## Workaround in use here

joern-ext does not call `joern-parse`. It invokes the frontend launcher directly and applies the
post-processing layer and the data-flow overlay itself, which also makes the two argument sets
separable.
