# Pixel Ligero para Android

Aplicación Android instalable que conserva una copia local de la versión móvil del sitio.

## Funcionamiento

- En cada apertura consulta el manifiesto de archivos offline.
- Descarga los archivos publicados en una carpeta temporal.
- Comprueba que exista `index.html`.
- Sustituye la copia anterior solo después de completar la descarga.
- Si no hay conexión o falla la descarga, conserva y abre la última copia válida.

## Publicación web necesaria

El sitio debe publicar `/offline/manifest.json`, con este formato:

```json
{
  "version": "1.0.0",
  "files": [
    { "path": "index.html", "url": "/index.html" },
    { "path": "css/style.css", "url": "/css/style.css" },
    { "path": "js/app.js", "url": "/js/app.js" }
  ]
}
```

La lista debe incluir todos los archivos necesarios para que el sitio funcione sin internet: hojas de estilo, JavaScript, imágenes, iconos y fuentes. Los recursos remotos no incluidos en el manifiesto no estarán disponibles offline.

## APK

GitHub Actions compila una APK de depuración al subir cambios a `main` o al ejecutar manualmente el workflow. El archivo aparece en Actions como artefacto `pixel-ligero-debug-apk`.
