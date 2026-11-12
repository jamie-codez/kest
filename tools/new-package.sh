#!/usr/bin/env bash
# Scaffold a new Kest package: tools/new-package.sh <name> "<description>" [--module]
#   name   kebab-case, becomes the artifact id: io.kest.framework:<name>
#   --module  also generates a @Module class and applies KSP (use for packages that provide injectable services)
# After running it the package is picked up by settings.gradle.kts, the BOM and the release workflow automatically.
set -euo pipefail
NAME="${1:?usage: new-package.sh <name> \"<description>\" [--module]}"
DESC="${2:-Kest $NAME}"
MODULE="${3:-}"
[[ "$NAME" =~ ^[a-z][a-z0-9-]*$ ]] || { echo "name must be kebab-case (a-z, 0-9, -)"; exit 1; }

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DIR="$ROOT/packages/$NAME"
[ -e "$DIR" ] && { echo "packages/$NAME already exists"; exit 1; }

PKG="io.kest.$(echo "$NAME" | tr -d '-')"
PASCAL="$(echo "$NAME" | awk -F- '{for(i=1;i<=NF;i++) printf toupper(substr($i,1,1)) substr($i,2)}')"
SRC="$DIR/src/main/kotlin/$(echo "$PKG" | tr . /)"
mkdir -p "$SRC" "$DIR/src/test/kotlin"

if [ "$MODULE" = "--module" ]; then
cat > "$DIR/build.gradle.kts" <<GRADLE
plugins { id("com.google.devtools.ksp") }   // generates ${PASCAL}Module_Kest
description = "$DESC"
dependencies {
    // add this package's own third-party libraries here, e.g. api("io.lettuce:lettuce-core:...")
}
GRADLE
cat > "$SRC/${PASCAL}Module.kt" <<KT
package $PKG

import io.kest.core.Injectable
import io.kest.core.Module

@Injectable
class ${PASCAL}Service

/** Import with: imports = [${PASCAL}Module::class] */
@Module(providers = [${PASCAL}Service::class], exports = [${PASCAL}Service::class])
class ${PASCAL}Module
KT
else
cat > "$DIR/build.gradle.kts" <<GRADLE
description = "$DESC"
dependencies {
    // add this package's own third-party libraries here
}
GRADLE
cat > "$SRC/${PASCAL}.kt" <<KT
package $PKG

// $DESC
KT
fi

cat > "$DIR/README.md" <<MD
# io.kest.framework:$NAME

$DESC

\`\`\`kotlin
implementation("io.kest.framework:$NAME")
\`\`\`
MD
echo "Created packages/$NAME  ->  io.kest.framework:$NAME"
echo "Next: implement it, add tests under src/test, then tag a release (see README 'Releasing')."
