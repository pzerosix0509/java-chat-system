"""DATA-01 integration checks using a real PostgreSQL 17 server and psql.

Uses PGHOST/PGPORT/PGUSER/PGPASSWORD. The role needs CREATEDB and pgcrypto.
Creates only uniquely named data01_* databases. No existing DB is modified.
"""
import argparse
import concurrent.futures
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--psql', default='psql')
parser.add_argument('--output', type=Path, default=ROOT / 'target/data01-evidence')
parser.add_argument('--keep-databases', action='store_true')
args = parser.parse_args()
args.output.mkdir(parents=True, exist_ok=True)
created = []
cases = []
prefix = 'data01_' + uuid.uuid4().hex[:10]


def psql(database, sql=None, file=None, variables=None, expect_error=None, cwd=None):
    command = [args.psql, '-X', '--no-password', '-v', 'ON_ERROR_STOP=1',
               '-v', 'VERBOSITY=verbose', '-d', database, '-t', '-A']
    for key, value in (variables or {}).items():
        command.extend(['-v', f'{key}={value}'])
    command.extend(['-f', str(file)] if file else ['-c', sql])
    env = dict(os.environ, PGCLIENTENCODING='UTF8')
    result = subprocess.run(command, cwd=cwd or ROOT, env=env,
                            capture_output=True, encoding='utf-8', errors='replace', timeout=120)
    # Credentials are inherited through environment and never printed.
    with (args.output / 'psql.log').open('a', encoding='utf-8') as log:
        log.write('$ ' + subprocess.list2cmdline(command) + '\n')
        log.write(result.stdout + result.stderr + '\n')
    if expect_error:
        assert result.returncode != 0 and expect_error in result.stderr, result.stderr
    else:
        assert result.returncode == 0, result.stderr
    return result.stdout.strip()


def record(name, check):
    check()
    cases.append({'case': name, 'developer_result': 'Pass'})
    print('PASS', name, flush=True)


def create(suffix, use_submission=False):
    name = prefix + '_' + suffix
    if use_submission:
        psql('postgres', file=ROOT / 'script/01_create_database.sql',
             variables={'db_name': name, 'db_owner': os.environ['PGUSER']})
    else:
        psql('postgres', sql=f'CREATE DATABASE "{name}"')
    created.append(name)
    return name


def fingerprint(database):
    tables = psql(database, sql="SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY 1").splitlines()
    # Sequences may advance on INSERT ... ON CONFLICT. Row data must stay equal.
    return {table: psql(database, sql=f"SELECT coalesce(jsonb_agg(row ORDER BY row::text),'[]'::jsonb) FROM (SELECT to_jsonb(t) AS row FROM public.\"{table}\" t) rows") for table in tables}


def legacy_rows(database, *, before_migrations=False):
    rows = fingerprint(database)
    # Compare only the columns present in the legacy row shape.
    for table, added in [('users', ['public_key', 'public_key_algorithm',
                                   'moderation_reason', 'locked_until']),
                         ('user_sessions', ['login_role']),
                         ('messages', ['client_message_id']),
                         ('direct_conversations', ['conversation_type']),
                         ('chat_groups', ['conversation_type'])]:
        values = json.loads(rows[table])
        for row in values:
            for name in added:
                row.pop(name, None)
            if table == 'users' and before_migrations:
                # Migration 006 adds these nullable fields without defaults.
                row.update(moderation_reason=None, locked_until=None)
        rows[table] = json.dumps(sorted(values, key=lambda row: json.dumps(row, sort_keys=True)), sort_keys=True)
    return rows


def catalog(database):
    return psql(database, sql="""
        SELECT 'column', table_name, column_name,
            data_type || ':' || is_nullable || ':' || coalesce(column_default,'') || ':' || coalesce(generation_expression,'')
        FROM information_schema.columns WHERE table_schema='public'
        UNION ALL
        SELECT 'constraint', c.relname, k.conname, pg_get_constraintdef(k.oid)
        FROM pg_constraint k JOIN pg_class c ON c.oid=k.conrelid
        JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public'
        UNION ALL
        SELECT 'index', tablename, indexname, indexdef FROM pg_indexes WHERE schemaname='public'
        ORDER BY 1,2,3
    """)


def assert_equal(actual, expected):
    assert actual == expected, f'Expected {expected!r}; actual {actual!r}'


def apply_migrations(database):
    for file in sorted((ROOT / 'script/migrations').glob('*.sql')):
        psql(database, file=file)


def verify_bundle():
    def normalized(text):
        text = re.sub(r'--[^\n]*', '', text)
        text = re.sub(r'^\\.*$', '', text, flags=re.M)
        text = re.sub(r'\b(BEGIN|COMMIT);', '', text, flags=re.I)
        return re.sub(r'\s+', '', text)
    files = sorted((ROOT / 'database/sql/schema').glob('[0-5]0_*.sql'))
    source = '\n'.join(file.read_text(encoding='utf-8-sig') for file in files)
    assert_equal(normalized((ROOT / 'script/02_create_tables.sql').read_text(encoding='utf-8-sig')), normalized(source))
    assert_equal(normalized((ROOT / 'script/05_views_and_reports.sql').read_text(encoding='utf-8-sig')),
                 normalized((ROOT / 'database/sql/schema/60_views.sql').read_text(encoding='utf-8-sig')))
    canonical = {file.name: file for file in (ROOT / 'database/sql/migrations').glob('*.sql')}
    submission = {file.name: file for file in (ROOT / 'script/migrations').glob('*.sql')}
    assert_equal(sorted(submission), sorted(canonical))
    for name, file in canonical.items():
        assert_equal(submission[name].read_text(encoding='utf-8-sig'), file.read_text(encoding='utf-8-sig'))


fresh = None
overall_result = 'Fail'
try:
    version = psql('postgres', sql='SHOW server_version_num')
    assert 170000 <= int(version) < 180000, 'Use PostgreSQL 17 for acceptance'
    record('TC-DATA-001 submission matches canonical schema/migrations', verify_bundle)
    fresh = create('fresh', use_submission=True)
    # Copy only script/ to a path containing spaces, outside the repository.
    # This proves the submission has no dependency on ../database/.
    import shutil
    with tempfile.TemporaryDirectory(prefix='data01 submission ') as temp:
        bundle = Path(temp) / 'script'
        shutil.copytree(ROOT / 'script', bundle)
        record('TC-DATA-002 clean standalone submission import from unrelated cwd',
               lambda: psql(fresh, file=bundle / 'install.sql', cwd=Path(temp)))
    record('TC-DATA-003 nineteen application tables', lambda: assert_equal(
        psql(fresh, sql="SELECT count(*) FROM pg_tables WHERE schemaname='public'"), '19'))
    record('TC-DATA-004 utility/report queries execute',
           lambda: psql(fresh, file=ROOT / 'script/06_utility_queries.sql'))
    before = fingerprint(fresh)
    record('TC-DATA-005 sequential seed replay preserves every row', lambda: (
        psql(fresh, file=ROOT / 'script/04_sample_data.sql'), assert_equal(fingerprint(fresh), before)))
    def concurrent_seed():
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(psql, fresh, file=ROOT / 'script/04_sample_data.sql') for _ in range(2)]
            for future in futures:
                future.result()
        assert_equal(fingerprint(fresh), before)
    record('TC-DATA-006 concurrent seed replay preserves every row', concurrent_seed)
    record('TC-DATA-007 friend count oracle', lambda: assert_equal(psql(fresh, sql="""
        SELECT direct_friends_count || ',' || friends_of_friends_count || ',' || network_size_including_friends_of_friends
        FROM v_user_friend_counts JOIN users USING(user_id) WHERE username='demo_an'
    """), '1,1,2'))
    record('TC-DATA-008 fixed multi-year activity data', lambda: assert_equal(psql(fresh, sql="""
        SELECT count(*) || ',' || count(DISTINCT extract(year FROM started_at)) FROM user_sessions
    """), '23,2'))
    user = "(SELECT user_id FROM users WHERE username='demo_an')"
    conversation = "(SELECT conversation_id FROM direct_conversations LIMIT 1)"
    group = "(SELECT conversation_id FROM chat_groups WHERE encryption_enabled=FALSE LIMIT 1)"
    negatives = [
        ('duplicate username', '23505', "INSERT INTO users(username,full_name,email,password_hash) VALUES ('demo_an','x','new@example.test','x')"),
        ('duplicate email', '23505', "INSERT INTO users(username,full_name,email,password_hash) VALUES ('new_user','x','an@example.test','x')"),
        ('invalid status', '23514', f"UPDATE users SET status='UNKNOWN' WHERE user_id={user}"),
        ('invalid gender', '23514', f"UPDATE users SET gender='UNKNOWN' WHERE user_id={user}"),
        ('deleted state without timestamp', '23514', f"UPDATE users SET status='DELETED' WHERE user_id={user}"),
        ('half public key', '23514', f"UPDATE users SET public_key_algorithm=NULL WHERE user_id={user}"),
        ('empty public key', '23514', f"UPDATE users SET public_key=''::bytea WHERE user_id={user}"),
        ('missing user FK', '23503', f"INSERT INTO user_blocks VALUES ({user},-1,now())"),
        ('self block', '23514', f"INSERT INTO user_blocks VALUES ({user},{user},now())"),
        ('self friend', '23514', f"INSERT INTO friendships VALUES ({user},{user},now())"),
        ('self request', '23514', f"INSERT INTO friend_requests(sender_id,receiver_id) VALUES ({user},{user})"),
        ('invalid request status', '23514', "UPDATE friend_requests SET status='UNKNOWN'"),
        ('reverse pending duplicate', '23505', "INSERT INTO friend_requests(sender_id,receiver_id) SELECT receiver_id,sender_id FROM friend_requests WHERE status='PENDING' LIMIT 1"),
        ('wrong direct subtype', '23514', "UPDATE direct_conversations SET conversation_type='GROUP'"),
        ('wrong group subtype', '23514', "UPDATE chat_groups SET conversation_type='DIRECT'"),
        ('wrong parent subtype FK', '23503', f"INSERT INTO chat_groups(conversation_id,group_name,created_by) VALUES ({conversation},'wrong',{user})"),
        ('invalid conversation type', '23514', "INSERT INTO conversations(conversation_type,created_by) SELECT 'UNKNOWN',user_id FROM users LIMIT 1"),
        ('invalid group key version', '23514', "UPDATE chat_groups SET current_key_version=0 WHERE encryption_enabled"),
        ('invalid member role', '23514', "UPDATE conversation_members SET member_role='OWNER'"),
        ('invalid member time', '23514', "UPDATE conversation_members SET left_at=joined_at-INTERVAL '1 second'"),
        ('nonmember sender', '23503', f"INSERT INTO messages(conversation_id,sender_id,body_text) SELECT {group},user_id,'bad' FROM users WHERE username='demo_locked'"),
        ('plaintext with algorithm', '23514', "UPDATE messages SET encryption_algorithm='AES-256-GCM' WHERE body_text IS NOT NULL"),
        ('encrypted key version zero', '23514', "UPDATE messages SET key_version=0 WHERE ciphertext IS NOT NULL"),
        ('encrypted key version negative', '23514', "UPDATE messages SET key_version=-1 WHERE ciphertext IS NOT NULL"),
        ('encrypted missing nonce', '23514', "UPDATE messages SET nonce=NULL WHERE ciphertext IS NOT NULL"),
        ('invalid message type', '23514', "UPDATE messages SET message_type='UNKNOWN'"),
        ('invalid message edit time', '23514', "UPDATE messages SET edited_at=created_at-INTERVAL '1 second'"),
        ('invalid message delete time', '23514', "UPDATE messages SET deleted_at=created_at-INTERVAL '1 second'"),
        ('envelope version zero', '23514', "UPDATE conversation_key_envelopes SET key_version=0"),
        ('envelope version negative', '23514', "UPDATE conversation_key_envelopes SET key_version=-1"),
        ('duplicate envelope', '23505', "INSERT INTO conversation_key_envelopes SELECT * FROM conversation_key_envelopes LIMIT 1"),
        ('bad session time', '23514', "UPDATE user_sessions SET last_seen_at=started_at-INTERVAL '1 second'"),
        ('self spam report', '23514', f"INSERT INTO spam_reports(reporter_id,reported_user_id) VALUES ({user},{user})"),
        ('invalid report status', '23514', "UPDATE spam_reports SET status='UNKNOWN'"),
        ('invalid review time', '23514', "UPDATE spam_reports SET reviewed_at=created_at-INTERVAL '1 second'"),
        ('bad reset expiry', '23514', "UPDATE password_reset_tokens SET expires_at=created_at"),
        ('invalid login status', '23514', "UPDATE login_history SET login_status='UNKNOWN'"),
        ('invalid LLM feature', '23514', "UPDATE llm_usage_logs SET feature='UNKNOWN'"),
        ('invalid LLM status', '23514', "UPDATE llm_usage_logs SET status='UNKNOWN'"),
    ]
    for label, state, sql in negatives:
        record('TC-DATA-NEG ' + label, lambda s=sql, e=state: psql(fresh, sql=s, expect_error=e))
    assert_equal(fingerprint(fresh), before)
    record('TC-DATA-009 case-sensitive account identifiers', lambda: psql(fresh, sql="""
        BEGIN;
        INSERT INTO users(username,full_name,email,password_hash)
        VALUES ('DEMO_AN','Case test','AN@example.test','fixture');
        ROLLBACK;
    """))
    record('TC-DATA-010 updated_at trigger changes timestamp', lambda: assert_equal(psql(fresh, sql=f"""
        BEGIN;
        UPDATE users SET updated_at='2000-01-01T00:00:00Z' WHERE user_id={user};
        SELECT updated_at > '2000-01-01T00:00:00Z' FROM users WHERE user_id={user};
        ROLLBACK;
    """).splitlines()[-2], 't'))
    # Build an actual legacy database, populate it before applying migrations.
    legacy = create('legacy')
    psql(legacy, file=ROOT / 'src/test/resources/data01/legacy-schema.sql')
    legacy_seed = ROOT / 'src/test/resources/data01/legacy-data.sql'
    psql(legacy, file=legacy_seed)
    legacy_before = legacy_rows(legacy, before_migrations=True)
    # Simulate the documented pre-001 LLM baseline.
    psql(legacy, sql='ALTER TABLE llm_usage_logs DROP COLUMN conversation_id, DROP COLUMN source_message_id, DROP COLUMN error_message')
    apply_migrations(legacy)
    record('TC-DATA-011 legacy migrations reach current schema', lambda: assert_equal(catalog(legacy), catalog(fresh)))
    record('TC-DATA-012 all legacy rows survive', lambda: (
        assert_equal(legacy_rows(legacy), legacy_before),
        assert_equal(psql(legacy, sql='''
            SELECT count(*) FROM users
            WHERE moderation_reason IS NOT NULL OR locked_until IS NOT NULL
        '''), '0')))
    # Verify replay preserves the new columns after ADMIN-01 has populated them.
    psql(legacy, sql='''
        UPDATE users SET moderation_reason='Fixture moderation reason',
            locked_until='2030-01-01T00:00:00Z' WHERE username='demo_locked'
    ''')
    snapshot = fingerprint(legacy)
    apply_migrations(legacy)
    record('TC-DATA-013 migration replay preserves data/catalog', lambda: (
        assert_equal(fingerprint(legacy), snapshot), assert_equal(catalog(legacy), catalog(fresh))))
    rollback = create('rollback')
    psql(rollback, file=ROOT / 'src/test/resources/data01/legacy-schema.sql')
    psql(rollback, file=legacy_seed)
    psql(rollback, sql="INSERT INTO chat_groups(conversation_id,group_name,created_by) SELECT conversation_id,'invalid legacy',created_by FROM conversations WHERE conversation_type='DIRECT'")
    snapshot = fingerprint(rollback)
    old_catalog = catalog(rollback)
    record('TC-DATA-014 invalid legacy aborts migration without changes', lambda: (
        psql(rollback, file=ROOT / 'script/migrations/002_update_auth_and_conversation_constraints.sql', expect_error='P0001'),
        assert_equal(fingerprint(rollback), snapshot), assert_equal(catalog(rollback), old_catalog)))
    included = create('include')
    with tempfile.TemporaryDirectory(prefix='data01 unrelated cwd ') as temp:
        record('TC-DATA-015 canonical includes resolve outside repo', lambda: psql(
            included, file=ROOT / 'database/sql/chat_app_schema.sql', cwd=temp))
    record('TC-DATA-016 canonical and submission schemas agree', lambda: assert_equal(catalog(included), catalog(fresh)))
    record('TC-DATA-017 schema rerun preserves seed data', lambda: (
        psql(fresh, file=ROOT / 'script/02_create_tables.sql'), assert_equal(fingerprint(fresh), before)))
    # Exercise partial-column upgrade paths seen during manual development.
    partial = create('partial')
    psql(partial, file=ROOT / 'src/test/resources/data01/legacy-schema.sql')
    psql(partial, sql="ALTER TABLE users ADD COLUMN public_key BYTEA; ALTER TABLE chat_groups ADD COLUMN conversation_type VARCHAR(10)")
    apply_migrations(partial)
    record('TC-DATA-018 partial empty schema upgrade', lambda: assert_equal(catalog(partial), catalog(fresh)))
    record('TC-DATA-019 FK/CHECK/index/trigger catalog audit', lambda: assert_equal(psql(fresh, sql="""
        SELECT
          (SELECT count(*) FROM pg_constraint WHERE connamespace='public'::regnamespace AND contype='f') || ',' ||
          (SELECT count(*) FROM pg_constraint WHERE connamespace='public'::regnamespace AND contype='c') || ',' ||
          (SELECT count(*) FROM pg_indexes WHERE schemaname='public') || ',' ||
          (SELECT count(*) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
              WHERE c.relnamespace='public'::regnamespace AND NOT t.tgisinternal)
    """), '33,29,61,4'))
    for table in ['conversations', 'chat_groups']:
        record('TC-DATA-020 updated_at trigger ' + table, lambda t=table: assert_equal(psql(fresh, sql=f"""
            BEGIN;
            UPDATE {t} SET updated_at='2000-01-01T00:00:00Z';
            SELECT bool_and(updated_at > '2000-01-01T00:00:00Z') FROM {t};
            ROLLBACK;
        """).splitlines()[-2], 't'))
    overall_result = 'Pass'
finally:
    summary = {
        'utc': datetime.datetime.now(datetime.timezone.utc).isoformat(),
        'fresh_database': fresh, 'cases': cases,
        'developer_result': overall_result,
        'independent_qa': 'Not run; tester/reviewer confirmation required',
        'sha256': {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
                   for folder in ['script', 'database/sql'] for p in (ROOT / folder).rglob('*.sql')}
    }
    (args.output / 'summary.json').write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding='utf-8')
    if not args.keep_databases:
        for name in reversed(created):
            assert re.fullmatch(r'data01_[0-9a-f]{10}_[a-z]+', name)
            psql('postgres', sql=f'DROP DATABASE "{name}"')
