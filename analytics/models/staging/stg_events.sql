-- One row per platform event, payload kept as JSON. Everything downstream reads from here.
select
    json_extract_string(json, '$.type')                          as event_type,
    to_timestamp(json_extract(json, '$.atMs')::bigint / 1000.0)  as event_at,
    json                                                          as payload
from read_json_objects('{{ var("events_path") }}', format = 'newline_delimited')
