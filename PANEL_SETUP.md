-- Pixel Ligero: configurar contraseña del panel privado
-- Ejecuta este bloque UNA SOLA VEZ en Supabase > SQL Editor.
-- Sustituye CAMBIA_ESTA_CONTRASENA por una contraseña larga y única.
-- No reutilices la contraseña de tu cuenta de Supabase.

insert into private.panel_config (id, password_hash)
values (
  1,
  extensions.crypt('CAMBIA_ESTA_CONTRASENA', extensions.gen_salt('bf', 12))
)
on conflict (id) do update
set password_hash = excluded.password_hash;

-- Comprueba que quedó configurada:
select public.panel_login('CAMBIA_ESTA_CONTRASENA') as password_configured;
-- Debe devolver true. Después no compartas la contraseña en chats ni repositorios.
