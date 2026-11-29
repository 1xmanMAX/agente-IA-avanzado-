"""Construir documentos CONVERSANDO, sin comandos:

- proponer_estructura: muestra en el chat una tarjeta con las partes del documento. El usuario las mueve,
  quita, renombra o añade otras, y responde «Así está bien» o «Proponme otra». La versión que aprueba es la
  estructura del documento.
- pedir_datos: muestra un formulario corto (texto, número, fecha, opciones, sí/no, archivos). El usuario lo
  llena con lo que sabe; lo que deja en blanco es «no lo sé todavía».

Si hay un documento en curso en el modo guiado (herramienta guia), lo aprobado y lo respondido se guardan
en él automáticamente.
"""
from __future__ import annotations

import json

from .base import ToolContext, ToolError, ToolResult, tool

TIPOS_PARTE = ["texto", "datos", "tabla", "cronograma", "fotos", "preguntas", "firma"]
TIPOS_CAMPO = ["texto", "texto_largo", "numero", "fecha", "opciones", "si_no", "archivo"]


def _guia(ctx):
    from ..guia import Guia
    g = Guia(ctx)
    return g if g.objetivo else None


@tool("proponer_estructura",
      """Propón la ESTRUCTURA de lo que el usuario quiere hacer (informe, cronograma, memoria, acta, plan…) en una
      tarjeta EDITABLE del chat: el usuario puede mover las partes, quitarlas, renombrarlas o añadir otras, y la
      devuelve aprobada o pide otra propuesta. Úsala al principio de cualquier documento, en cuanto sepas qué quiere.
      - Si hay un documento en curso (guia), puedes llamarla SIN 'partes': propone la de su plantilla (en los formatos
        de la Directiva 017-2023 las partes exigidas por la norma vienen marcadas como obligatorias).
      - Si es un documento a medida, da tú las partes, cada una con: titulo, descripcion (qué contendrá, en 1 línea),
        tipo (texto | datos | tabla | cronograma | fotos | preguntas | firma), columnas (si es tabla o cronograma).
      - 'sugerencias': partes opcionales que el usuario puede añadir con un toque.
      Devuelve la estructura aprobada (y la aplica al documento en curso) o el comentario del usuario.""",
      {"properties": {
          "titulo": {"type": "string", "description": "Nombre del documento, p. ej. «Cronograma de obra — Pistas Jr. Lima»."},
          "mensaje": {"type": "string", "description": "Una frase para el usuario sobre la propuesta."},
          "partes": {"type": "array", "items": {"type": "object", "properties": {
              "id": {"type": "string"}, "titulo": {"type": "string"}, "descripcion": {"type": "string"},
              "tipo": {"type": "string", "enum": TIPOS_PARTE}, "columnas": {"type": "array", "items": {"type": "string"}},
              "obligatorio": {"type": "boolean"}}, "required": ["titulo"]}},
          "sugerencias": {"type": "array", "items": {"type": "object", "properties": {
              "titulo": {"type": "string"}, "descripcion": {"type": "string"},
              "tipo": {"type": "string", "enum": TIPOS_PARTE}, "columnas": {"type": "array", "items": {"type": "string"}}},
              "required": ["titulo"]}}}})
def proponer_estructura(ctx: ToolContext, titulo: str = "", mensaje: str = "", partes: list | None = None,
                        sugerencias: list | None = None) -> ToolResult:
    g = _guia(ctx)
    if not partes:
        if g is None:
            raise ToolError("Da las 'partes' de la estructura (o inicia el documento con guia para usar su plantilla).")
        partes = g.estructura_propuesta()
        if not partes:
            raise ToolError("Este documento es a medida: propón tú las 'partes'.")
    partes = [{"id": p.get("id") or f"p{i + 1}", "titulo": p.get("titulo", ""), "descripcion": p.get("descripcion", ""),
               "tipo": p.get("tipo") or "texto", "columnas": p.get("columnas") or [], "obligatorio": bool(p.get("obligatorio"))}
              for i, p in enumerate(partes)]
    titulo = titulo or (g.st.get("titulo") if g else "") or ((g.plantilla() or {}).get("name") if g else "") or "Documento"
    form = {"kind": "estructura", "titulo": titulo, "partes": partes, "sugerencias": sugerencias or [],
            "tipos": TIPOS_PARTE}
    ans = ctx.ask_form(mensaje or "Esta es la estructura que propongo. Muévela, quita o añade partes y dime si va así.", form)
    if ans is None:
        lista = "\n".join(f"{i}. {p['titulo']} — {p['descripcion']}" for i, p in enumerate(partes, 1))
        return ToolResult("No hay interfaz para la tarjeta: muestra esta estructura en el chat como lista numerada y "
                          f"pregunta si la aprueba o qué cambia:\n{lista}")
    acc = ans.get("accion")
    if acc == "texto":
        return ToolResult(f"El usuario respondió en el chat (no editó la tarjeta): «{ans.get('texto')}». Ajusta la "
                          "propuesta según lo que dijo y vuelve a mostrarla con proponer_estructura.")
    if acc == "otra":
        return ToolResult("El usuario pide OTRA propuesta. Su comentario: «" + (ans.get("comentario") or "—")
                          + "». Partes que dejó en la tarjeta: " + json.dumps([p.get("titulo") for p in ans.get("partes", [])],
                                                                               ensure_ascii=False)
                          + ". Haz una nueva propuesta teniendo eso en cuenta.")
    final = [p for p in ans.get("partes", []) if str(p.get("titulo", "")).strip()]
    if not final:
        raise ToolError("La estructura quedó vacía; pregunta al usuario qué partes quiere.")
    txt = (f"ESTRUCTURA APROBADA ({len(final)} partes): " + "; ".join(p["titulo"] for p in final)
           + (f"\nComentario del usuario: {ans['comentario']}" if ans.get("comentario") else ""))
    data = {}
    if g is not None:
        res = g.aplicar_estructura(final, titulo)
        if res["obligatorias_quitadas"]:
            txt += ("\nATENCIÓN: quitó partes que la norma exige: " + ", ".join(res["obligatorias_quitadas"])
                    + ". Díselo en una frase (puede volver a añadirlas) y continúa.")
        est = g.estado()
        todos = g.todos(est)
        ctx.state["todos"] = todos
        data = {"todos": todos}
        txt += "\n\n" + g.texto(est)
    return ToolResult(txt, data=data)


@tool("pedir_datos",
      """Pide DATOS al usuario con un FORMULARIO corto en el chat (en vez de preguntar en prosa). Agrupa de 2 a 8
      campos del mismo tema; cada campo: key (clave exacta que usarás, p. ej. las que da la guía), label (en palabras
      simples), tipo (texto | texto_largo | numero | fecha | opciones | si_no | archivo), opciones (si es «opciones»),
      ayuda (por qué se pide o de dónde sacarlo), ejemplo, valor (si ya lo sabes, para que solo lo confirme) y
      requerido. Lo que el usuario deja en blanco es «no lo sé todavía»: no insistas, sigue y vuelve después.
      Si hay un documento en curso, indica 'paso' (el paso de la guía al que van los datos: obra, categoria,
      periodo, cifras, datos, datos_extra, firmantes, notas…) y se guardan solos. Para las preguntas Sí/No/N.A. de
      un formato usa paso='checklist' y key='<seccion>:<n>' con tipo 'opciones'.""",
      {"properties": {
          "titulo": {"type": "string", "description": "Título corto del formulario, p. ej. «Datos de la obra»."},
          "mensaje": {"type": "string"},
          "campos": {"type": "array", "items": {"type": "object", "properties": {
              "key": {"type": "string"}, "label": {"type": "string"},
              "tipo": {"type": "string", "enum": TIPOS_CAMPO}, "opciones": {"type": "array", "items": {"type": "string"}},
              "ayuda": {"type": "string"}, "ejemplo": {"type": "string"}, "valor": {},
              "requerido": {"type": "boolean"}}, "required": ["key", "label"]}},
          "paso": {"type": "string"}},
       "required": ["campos"]})
def pedir_datos(ctx: ToolContext, campos: list, titulo: str = "", mensaje: str = "", paso: str = "") -> ToolResult:
    if not campos:
        raise ToolError("Indica al menos un campo.")
    campos = [{"key": c["key"], "label": c.get("label") or c["key"], "tipo": c.get("tipo") or "texto",
               "opciones": c.get("opciones") or [], "ayuda": c.get("ayuda", ""), "ejemplo": c.get("ejemplo", ""),
               "valor": c.get("valor"), "requerido": bool(c.get("requerido"))} for c in campos[:12]]
    g = _guia(ctx)
    if g is not None:   # valores que ya se conocen: el usuario solo confirma
        conocidos = {**((g.obra().campos_informe() if g.obra() else {}) if hasattr(g, "obra") else {}), **g.st["datos"]}
        for c in campos:
            if c["valor"] in (None, "") and conocidos.get(c["key"]) not in (None, ""):
                c["valor"] = conocidos[c["key"]]
    form = {"kind": "datos", "titulo": titulo or "Datos", "campos": campos}
    ans = ctx.ask_form(mensaje or "Completa lo que sepas; lo que dejes en blanco lo vemos después.", form)
    if ans is None:
        return ToolResult("No hay interfaz para el formulario: pide estos datos en el chat, de 2 en 2: "
                          + "; ".join(c["label"] for c in campos))
    if ans.get("accion") == "texto":
        return ToolResult(f"El usuario respondió en el chat: «{ans.get('texto')}». Extrae de ahí los datos que puedas "
                          "y continúa (con guia aportar si hay documento en curso).")
    if ans.get("accion") == "luego":
        return ToolResult("El usuario prefiere completar estos datos más tarde. Sigue con otra parte y vuelve después."
                          + (f" Comentario: {ans['comentario']}" if ans.get("comentario") else ""))
    valores = {k: v for k, v in (ans.get("valores") or {}).items() if v not in (None, "", [])}
    archivos = [a for lst in (ans.get("archivos") or {}).values() for a in (lst or [])]
    vacios = [c["label"] for c in campos if c["key"] not in valores and not (ans.get("archivos") or {}).get(c["key"])]
    out = ("Datos recibidos:\n" + "\n".join(f"- {c['label']}: {valores[c['key']]}" for c in campos if c["key"] in valores)
           + (f"\nArchivos: {', '.join(archivos)}" if archivos else "")
           + (f"\nSin responder (no lo sabe aún): {', '.join(vacios)}" if vacios else "")
           + (f"\nComentario: {ans['comentario']}" if ans.get("comentario") else ""))
    data = {}
    if g is not None:
        g.registrar_campos(campos)
        avisos = []
        try:
            if paso == "checklist":
                por_sec: dict[str, list] = {}
                for k, v in valores.items():
                    sec, _, n = k.partition(":")
                    por_sec.setdefault(sec, []).append({"n": n, "r": v, "c": valores.get(f"{k}:comentario", "")})
                for sec, resp in por_sec.items():
                    if not sec.endswith(":comentario"):
                        avisos += g.aportar("checklist", {"seccion": sec, "respuestas": [r for r in resp if not r["n"].endswith("comentario")]})
            elif paso in ("notas",):
                avisos += g.aportar("notas", texto="\n".join(str(v) for v in valores.values()), archivos=archivos)
            elif paso:
                avisos += g.aportar(paso, datos=valores, archivos=archivos)
            else:
                avisos += g.aportar("datos", datos=valores)
                if archivos:
                    avisos += g.aportar("sustento", archivos=archivos)
        except ValueError as e:
            avisos.append(str(e))
        est = g.estado()
        todos = g.todos(est)
        ctx.state["todos"] = todos
        data = {"todos": todos}
        if avisos:
            out += "\nAVISOS (coméntalos con el usuario):\n- " + "\n- ".join(avisos)
        out += "\n\n" + g.texto(est)
    return ToolResult(out, data=data)
