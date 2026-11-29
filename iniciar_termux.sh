#!/data/data/com.termux/files/usr/bin/bash
# PixAgent en Android con Termux (el teléfono hace de servidor; sin PC). Instálalo antes con
# instalar_android.sh. Lo que necesita PyMuPDF en el PC (ver páginas de PDF como imagen, capturas de
# mini apps) aquí funciona en modo reducido; los escaneados se leen igual (se envían a Claude como PDF).
set -e
cd "$(dirname "$0")"
[ -f .termux_ok ] || exec ./instalar_android.sh
termux-wake-lock 2>/dev/null || true          # que Android no duerma el servidor
PUERTO="${PIXAGENT_PORT:-8765}"
if ! curl -fs "http://127.0.0.1:$PUERTO/api/health" >/dev/null 2>&1 && ! curl -fs "http://127.0.0.1:$PUERTO/" >/dev/null 2>&1; then
  python -m pixagent serve --no-browser --port "$PUERTO" "$@" &
  for i in $(seq 1 30); do curl -fs "http://127.0.0.1:$PUERTO/" >/dev/null 2>&1 && break; sleep 0.5; done
fi
termux-open-url "http://127.0.0.1:$PUERTO/" 2>/dev/null || echo "Abre http://127.0.0.1:$PUERTO/ en el navegador"
echo "PixAgent funcionando. Deja Termux abierto (puedes minimizarlo). Para cerrarlo: Ctrl+C o «Exit» en la notificación."
wait
