-- 0025: a public bucket for the in-app guide videos (2026-11-03). The setup video in «لنجهّز
-- سبّاق معًا» streams from here; the releases bucket takes APK files only and the maps bucket
-- map data only, so a video had nowhere to go. Read by anyone (no account needed to learn the
-- setup); written only from the dashboard or with the service key.
do $$
begin
    if exists (select 1 from information_schema.tables where table_schema = 'storage' and table_name = 'buckets') then
        insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
        values ('media', 'media', true, 26214400, array['video/mp4'])
        on conflict (id) do update set public = true, file_size_limit = excluded.file_size_limit,
            allowed_mime_types = excluded.allowed_mime_types;
    end if;
end $$;
