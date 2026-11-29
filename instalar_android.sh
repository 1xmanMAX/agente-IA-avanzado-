#!/data/data/com.termux/files/usr/bin/bash
# PixAgent en Android (sin PC), con Termux. Instala o actualiza con UNA línea:
#   curl -fsSL https://raw.githubusercontent.com/1xmanMAX/agente-IA-avanzado-/claude/pixpin-advanced-ai-agent-a3qixb/instalar_android.sh | bash
# Termux se instala desde F-Droid (la versión de Google Play está abandonada y falla).
set -e
RAMA="${PIXAGENT_RAMA:-claude/pixpin-advanced-ai-agent-a3qixb}"
REPO="https://github.com/1xmanMAX/agente-IA-avanzado-.git"
DIR="$HOME/pixagent"
paso() { printf '\n\033[1;36m==> %s\033[0m\n' "$1"; }

if [ -z "$PREFIX" ] || [ ! -d /data/data/com.termux ]; then
  echo "Este instalador es para Termux en Android. En el PC usa instalar.bat (Windows) o iniciar.sh."; exit 1
fi

paso "Actualizando Termux (puede tardar unos minutos la primera vez)"
yes | pkg update -y >/dev/null 2>&1 || pkg update -y
pkg install -y git python python-pillow libjpeg-turbo

paso "Descargando PixAgent"
if [ -d "$DIR/.git" ]; then
  git -C "$DIR" fetch -q origin "$RAMA" && git -C "$DIR" checkout -q "$RAMA" && git -C "$DIR" reset -q --hard "origin/$RAMA"
else
  git clone -q --depth 1 -b "$RAMA" "$REPO" "$DIR"
fi
cd "$DIR"

paso "Instalando librerías de Python"
export ANDROID_API_LEVEL="$(getprop ro.build.version.sdk 2>/dev/null || echo 24)"   # lo piden las que se compilan
# pydantic-core (lo usa FastAPI) se compila con Rust si no hay paquete precompilado para Termux
pkg install -y python-pydantic-core >/dev/null 2>&1 || true
if ! pip install -q anthropic reportlab pypdf fastapi uvicorn websockets python-multipart; then
  paso "Compilando lo que falta con Rust (solo la primera vez; 10-20 minutos)"
  pkg install -y rust binutils
  pip install anthropic reportlab pypdf fastapi uvicorn websockets python-multipart
fi
# opcionales: leer Excel y Word (si fallan, la app funciona igual)
pip install -q openpyxl >/dev/null 2>&1 || true
pkg install -y python-lxml >/dev/null 2>&1 && pip install -q python-docx >/dev/null 2>&1 || true
pip install -q -e . --no-deps
touch .termux_ok

paso "Creando accesos directos"
mkdir -p "$HOME/.shortcuts"
cat > "$HOME/.shortcuts/PixAgent" <<SH
#!/data/data/com.termux/files/usr/bin/bash
cd "$DIR" && ./iniciar_termux.sh
SH
chmod +x "$HOME/.shortcuts/PixAgent" iniciar_termux.sh
cat > "$PREFIX/bin/pixagent-app" <<SH
#!/data/data/com.termux/files/usr/bin/bash
cd "$DIR" && ./iniciar_termux.sh "\$@"
SH
chmod +x "$PREFIX/bin/pixagent-app"

cat <<'TXT'

  Listo. Para abrir PixAgent:
   - escribe  pixagent-app  en Termux, o
   - añade el widget de «Termux:Widget» a la pantalla de inicio y toca «PixAgent».
  Se abre en el navegador. Desde el menú de Chrome → «Instalar app» queda con su propio icono
  y aparece en «Compartir» de la galería para enviar fotos y PDF.
  La primera vez pega tu clave de Anthropic en la pantalla de inicio de la app.
  Para actualizar, vuelve a ejecutar la misma línea de instalación.

TXT
exec ./iniciar_termux.sh
