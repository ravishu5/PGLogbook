-- =====================================================================
-- HOD direct user management RPCs & credential updates:
-- - add_faculty, remove_faculty, update_faculty_profile (with name/email)
-- - add_student, remove_student, update_student_details (with email/password)
-- =====================================================================

-- Preserve historical feedback text when a faculty account is removed.
alter table public.faculty_feedback alter column faculty_id drop not null;

-- Optional HOD override for a student's PG Year (1, 2, or 3).
alter table public.student_profiles
  add column if not exists pg_year_override int check (pg_year_override is null or pg_year_override between 1 and 3);

create or replace view public.v_student_overview with (security_invoker = true) as
select
  p.id as student_id,
  p.full_name,
  p.email,
  p.active,
  sp.university_reg_no,
  sp.institution,
  sp.university,
  sp.current_posting,
  sp.batch_id,
  b.name as batch_name,
  b.academic_year,
  sp.guide_id,
  g.full_name as guide_name,
  e.programme_start_date,
  e.duration_months,
  e.status as enrolment_status,
  app.completion_date(e.programme_start_date, e.duration_months) as completion_date,
  least(app.programme_month(e.programme_start_date, current_date), e.duration_months) as current_month,
  coalesce(sp.pg_year_override, app.pg_year(least(app.programme_month(e.programme_start_date, current_date), e.duration_months))) as pg_year,
  (select a.assignment_role from public.faculty_assignments a
    where a.student_id = p.id and a.faculty_id = auth.uid() and a.active limit 1) as my_assignment_role,
  (select count(*) from public.submissions s where s.student_id = p.id and s.template_code = 'MONTHLY'
     and s.status = 'COMPLETED')::int as monthly_completed,
  (select count(*) from public.submissions s where s.student_id = p.id and s.template_code = 'MONTHLY'
     and s.period_no <= app.programme_month(e.programme_start_date, current_date)
     and s.status in ('NOT_STARTED', 'DRAFT', 'RETURNED'))::int as monthly_overdue_or_open,
  (select count(*) from public.submissions s where s.student_id = p.id and s.deleted_at is null
     and s.status in ('SUBMITTED', 'FACULTY_REVIEW_PENDING', 'HOD_REVIEW_PENDING'))::int as pending_reviews,
  (select count(*) from public.submissions s join public.form_templates t on t.code = s.template_code
    where s.student_id = p.id and s.deleted_at is null and t.category = 'LOG' and s.status <> 'NOT_STARTED')::int as log_entries,
  (select count(*) from public.competency_signoffs c where c.student_id = p.id and c.status = 'APPROVED')::int as signoffs_approved,
  (select count(*) from public.competencies c where c.active)::int as signoffs_total,
  (select count(*) from public.submissions s where s.student_id = p.id and s.template_code = 'ANNUAL_REVIEW'
     and s.status = 'COMPLETED')::int as annual_reviews_completed,
  cert.certificate_no,
  cert.issued_at as certificate_issued_at
from public.profiles p
join public.student_profiles sp on sp.user_id = p.id
left join public.academic_batches b on b.id = sp.batch_id
left join public.profiles g on g.id = sp.guide_id
left join public.programme_enrolments e on e.student_id = p.id
left join public.certificates cert on cert.student_id = p.id and cert.status = 'ISSUED'
where p.role = 'STUDENT';

-- Allow remove_student (HOD-only transaction-scoped) to purge student submissions.
create or replace function app.protect_submission_delete()
returns trigger language plpgsql as $$
begin
  if current_setting('app.allow_student_removal', true) = 'true' then
    return old;
  end if;
  if old.submitted_at is not null or old.status not in ('DRAFT', 'NOT_STARTED') then
    raise exception using errcode = 'PT403', message = 'Submitted or reviewed records cannot be deleted';
  end if;
  return old;
end $$;

create or replace function app.create_auth_user(p_email text, p_password text)
returns uuid language plpgsql security definer set search_path = public, extensions as $$
declare
  v_id uuid := gen_random_uuid();
  v_hash text := crypt(p_password, gen_salt('bf'));
  v_has_gotrue boolean;
begin
  select exists(
    select 1 from information_schema.columns
     where table_schema = 'auth' and table_name = 'users' and column_name = 'aud'
  ) into v_has_gotrue;

  if v_has_gotrue then
    execute $q$
      insert into auth.users (
        id, instance_id, aud, role, email, encrypted_password,
        email_confirmed_at, raw_app_meta_data, raw_user_meta_data,
        created_at, updated_at, confirmation_token, email_change, email_change_token_new, recovery_token
      ) values (
        $1, '00000000-0000-0000-0000-000000000000'::uuid, 'authenticated', 'authenticated',
        $2, $3, now(), '{"provider":"email","providers":["email"]}'::jsonb, '{}'::jsonb,
        now(), now(), '', '', '', ''
      )
    $q$ using v_id, p_email, v_hash;
  else
    insert into auth.users (id, email, encrypted_password)
    values (v_id, p_email, v_hash);
  end if;

  return v_id;
end $$;

create or replace function public.add_faculty(
  p_name text,
  p_email text,
  p_password text,
  p_designation text default null,
  p_unit text default null,
  p_is_unit_head boolean default false
)
returns public.v_staff_directory
language plpgsql security definer set search_path = public, extensions as $$
declare
  v_email text := lower(btrim(coalesce(p_email, '')));
  v_name text := btrim(coalesce(p_name, ''));
  v_id uuid;
  v_row public.v_staff_directory;
begin
  perform app.require_role('HOD');
  if v_email !~ '^[^@\s]+@[^@\s]+\.[^@\s]+$' then
    perform app.fail('PT422', 'A valid email address is required');
  end if;
  if v_name = '' then
    perform app.fail('PT422', 'Full name is required');
  end if;
  if length(coalesce(p_password, '')) < 6 then
    perform app.fail('PT422', 'Password must be at least 6 characters');
  end if;
  if exists (select 1 from public.profiles where lower(email) = v_email)
     or exists (select 1 from auth.users where lower(email) = v_email) then
    perform app.fail('PT409', 'An account with this email already exists');
  end if;

  perform app.set_audit('ADD_FACULTY');
  v_id := app.create_auth_user(v_email, p_password);

  insert into public.profiles (id, role, full_name, email, designation, active)
  values (v_id, 'FACULTY', v_name, v_email, nullif(btrim(coalesce(p_designation, '')), ''), true);

  insert into public.faculty_profiles (user_id, unit, is_unit_head)
  values (v_id, nullif(btrim(coalesce(p_unit, '')), ''), coalesce(p_is_unit_head, false));

  perform app.set_audit(null);
  select * into v_row from public.v_staff_directory where id = v_id;
  return v_row;
end $$;

create or replace function public.remove_faculty(p_faculty uuid)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform app.require_role('HOD');
  if p_faculty = auth.uid() then
    perform app.fail('PT400', 'You cannot remove yourself');
  end if;
  if not exists (select 1 from public.profiles where id = p_faculty and role in ('FACULTY', 'HOD')) then
    perform app.fail('PT404', 'Faculty member not found');
  end if;

  perform app.set_audit('REMOVE_FACULTY');

  update public.institution_settings set updated_by = null where updated_by = p_faculty;
  update public.academic_batches set created_by = null where created_by = p_faculty;
  update public.student_profiles set guide_id = null where guide_id = p_faculty;
  update public.faculty_assignments set assigned_by = null where assigned_by = p_faculty;
  update public.invitations set guide_id = null where guide_id = p_faculty;
  update public.invitations set invited_by = null where invited_by = p_faculty;
  update public.targets set created_by = null where created_by = p_faculty;
  update public.document_versions set published_by = null where published_by = p_faculty;
  update public.submissions set assessor_id = null where assessor_id = p_faculty;
  update public.submissions set reviewed_by = null where reviewed_by = p_faculty;
  update public.submissions set hod_reviewed_by = null where hod_reviewed_by = p_faculty;
  update public.submissions set created_by = null where created_by = p_faculty;
  update public.submissions set updated_by = null where updated_by = p_faculty;
  update public.attachments set uploaded_by = null where uploaded_by = p_faculty;
  update public.competency_signoffs set observed_by = null where observed_by = p_faculty;
  update public.competency_signoffs set supervised_by = null where supervised_by = p_faculty;
  update public.competency_signoffs set independent_by = null where independent_by = p_faculty;
  update public.competency_signoffs set final_by = null where final_by = p_faculty;
  update public.faculty_feedback set faculty_id = null where faculty_id = p_faculty;
  update public.certificates set issued_by = null where issued_by = p_faculty;

  delete from public.faculty_assignments where faculty_id = p_faculty;
  delete from public.notifications where recipient_id = p_faculty;
  delete from public.faculty_profiles where user_id = p_faculty;
  delete from public.profiles where id = p_faculty;
  delete from auth.users where id = p_faculty;

  perform app.set_audit(null);
end $$;

drop function if exists public.update_faculty_profile(uuid, text, text, boolean);

create or replace function public.update_faculty_profile(
  p_faculty uuid,
  p_full_name text,
  p_email text default null,
  p_designation text default null,
  p_unit text default null,
  p_is_unit_head boolean default false
)
returns void language plpgsql security definer set search_path = public as $$
declare
  v_name text := btrim(coalesce(p_full_name, ''));
  v_email text := nullif(lower(btrim(coalesce(p_email, ''))), '');
begin
  perform app.require_role('HOD');
  if not exists (select 1 from public.profiles where id = p_faculty and role in ('FACULTY', 'HOD')) then
    perform app.fail('PT404', 'Faculty member not found');
  end if;
  if v_name = '' then
    perform app.fail('PT422', 'Full name is required');
  end if;
  if v_email is not null then
    if v_email !~ '^[^@\s]+@[^@\s]+\.[^@\s]+$' then
      perform app.fail('PT422', 'A valid email address is required');
    end if;
    if exists (select 1 from public.profiles where id <> p_faculty and lower(email) = v_email)
       or exists (select 1 from auth.users where id <> p_faculty and lower(email) = v_email) then
      perform app.fail('PT409', 'An account with this email already exists');
    end if;
  end if;

  perform app.set_audit('UPDATE_FACULTY');
  update public.profiles
     set full_name = v_name,
         email = coalesce(v_email, email),
         designation = p_designation
   where id = p_faculty and role in ('FACULTY', 'HOD');

  if v_email is not null then
    update auth.users set email = v_email where id = p_faculty;
  end if;

  insert into public.faculty_profiles (user_id, unit, is_unit_head)
  values (p_faculty, p_unit, coalesce(p_is_unit_head, false))
  on conflict (user_id) do update
     set unit = excluded.unit, is_unit_head = excluded.is_unit_head, updated_at = now();
  perform app.set_audit(null);
end $$;

create or replace function public.add_student(
  p_name text,
  p_email text,
  p_password text,
  p_reg_no text,
  p_batch uuid default null,
  p_start date default current_date,
  p_guide uuid default null,
  p_posting text default null
)
returns public.v_student_overview
language plpgsql security definer set search_path = public, extensions as $$
declare
  v_email text := lower(btrim(coalesce(p_email, '')));
  v_name text := btrim(coalesce(p_name, ''));
  v_reg text := nullif(btrim(coalesce(p_reg_no, '')), '');
  v_settings public.institution_settings;
  v_id uuid;
  v_row public.v_student_overview;
begin
  perform app.require_role('HOD');
  if v_email !~ '^[^@\s]+@[^@\s]+\.[^@\s]+$' then
    perform app.fail('PT422', 'A valid email address is required');
  end if;
  if v_name = '' then
    perform app.fail('PT422', 'Full name is required');
  end if;
  if length(coalesce(p_password, '')) < 6 then
    perform app.fail('PT422', 'Password must be at least 6 characters');
  end if;
  if p_start is null then
    perform app.fail('PT422', 'Invalid programme start date');
  end if;
  if exists (select 1 from public.profiles where lower(email) = v_email)
     or exists (select 1 from auth.users where lower(email) = v_email) then
    perform app.fail('PT409', 'An account with this email already exists');
  end if;
  if v_reg is not null and exists (select 1 from public.student_profiles where university_reg_no = v_reg) then
    perform app.fail('PT409', 'University registration number already in use');
  end if;
  if p_guide is not null and not exists (select 1 from public.profiles where id = p_guide and role in ('FACULTY', 'HOD') and active) then
    perform app.fail('PT422', 'Guide must be an active faculty member');
  end if;

  select * into v_settings from public.institution_settings where id = 1;
  perform app.set_audit('ADD_STUDENT');

  v_id := app.create_auth_user(v_email, p_password);

  insert into public.profiles (id, role, full_name, email, designation, active)
  values (v_id, 'STUDENT', v_name, v_email, 'PG Resident', true);

  insert into public.student_profiles (user_id, university_reg_no, institution, university, batch_id, guide_id, current_posting)
  values (v_id, v_reg, v_settings.institution_name, v_settings.university_name, p_batch, p_guide, nullif(btrim(coalesce(p_posting, '')), ''));

  insert into public.programme_enrolments (student_id, programme_start_date, duration_months)
  values (v_id, p_start, coalesce(v_settings.programme_duration_months, 36));

  if p_guide is not null then
    insert into public.faculty_assignments (student_id, faculty_id, assignment_role, assigned_by)
    values (v_id, p_guide, 'GUIDE', auth.uid())
    on conflict do nothing;
  end if;

  perform app.set_audit(null);
  select * into v_row from public.v_student_overview where student_id = v_id;
  return v_row;
end $$;

create or replace function public.remove_student(p_student uuid)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform app.require_role('HOD');
  if not exists (select 1 from public.student_profiles where user_id = p_student) then
    perform app.fail('PT404', 'Student not found');
  end if;

  perform app.set_audit('REMOVE_STUDENT');
  perform set_config('app.allow_student_removal', 'true', true);

  delete from public.attachments where student_id = p_student;
  delete from public.certificates where student_id = p_student;
  delete from public.faculty_feedback where student_id = p_student;
  delete from public.competency_signoffs where student_id = p_student;
  delete from public.submissions where student_id = p_student;
  delete from public.notifications where recipient_id = p_student or student_id = p_student;
  delete from public.faculty_assignments where student_id = p_student;
  delete from public.programme_enrolments where student_id = p_student;
  delete from public.student_profiles where user_id = p_student;
  delete from public.profiles where id = p_student;
  delete from auth.users where id = p_student;

  perform set_config('app.allow_student_removal', 'false', true);
  perform app.set_audit(null);
end $$;

create or replace function public.update_student_details(p_student uuid, p_data jsonb)
returns void language plpgsql security definer set search_path = public, extensions as $$
declare
  v_key text;
  v_name text;
  v_email text;
  v_password text;
  v_pg_year int;
  v_enrol public.programme_enrolments;
  v_dur int;
  v_prog_month int;
  v_cur_month int;
  v_month_in_year int;
  v_desired_month int;
  v_new_start date;
begin
  perform app.require_role('HOD');
  if not exists (select 1 from public.student_profiles where user_id = p_student) then
    perform app.fail('PT404', 'Student not found');
  end if;
  for v_key in select jsonb_object_keys(p_data) loop
    if v_key not in ('full_name', 'email', 'password', 'university_reg_no', 'institution', 'university', 'batch_id', 'current_posting', 'pg_year') then
      perform app.fail('PT422', format('Field "%s" cannot be updated here', v_key));
    end if;
  end loop;

  if p_data ? 'full_name' then
    v_name := btrim(coalesce(p_data ->> 'full_name', ''));
    if v_name = '' then
      perform app.fail('PT422', 'Full name is required');
    end if;
  end if;

  if p_data ? 'email' and nullif(btrim(coalesce(p_data ->> 'email', '')), '') is not null then
    v_email := lower(btrim(p_data ->> 'email'));
    if v_email !~ '^[^@\s]+@[^@\s]+\.[^@\s]+$' then
      perform app.fail('PT422', 'A valid email address is required');
    end if;
    if exists (select 1 from public.profiles where id <> p_student and lower(email) = v_email)
       or exists (select 1 from auth.users where id <> p_student and lower(email) = v_email) then
      perform app.fail('PT409', 'An account with this email already exists');
    end if;
  end if;

  if p_data ? 'password' and coalesce(p_data ->> 'password', '') <> '' then
    v_password := p_data ->> 'password';
    if length(v_password) < 6 then
      perform app.fail('PT422', 'Password must be at least 6 characters');
    end if;
  end if;

  if p_data ? 'pg_year' and nullif(btrim(coalesce(p_data ->> 'pg_year', '')), '') is not null then
    begin
      v_pg_year := (btrim(p_data ->> 'pg_year'))::int;
    exception when others then
      perform app.fail('PT422', 'PG year must be 1, 2, or 3');
    end;
    if v_pg_year not between 1 and 3 then
      perform app.fail('PT422', 'PG year must be 1, 2, or 3');
    end if;
  end if;

  perform app.set_audit('UPDATE_STUDENT');

  if v_name is not null or v_email is not null then
    update public.profiles
       set full_name = coalesce(v_name, full_name),
           email = coalesce(v_email, email)
     where id = p_student and role = 'STUDENT';
  end if;

  if v_email is not null or v_password is not null then
    update auth.users
       set email = coalesce(v_email, email),
           encrypted_password = case when v_password is not null then crypt(v_password, gen_salt('bf')) else encrypted_password end
     where id = p_student;
  end if;

  update public.student_profiles set
    university_reg_no = case when p_data ? 'university_reg_no' then nullif(p_data ->> 'university_reg_no', '') else university_reg_no end,
    institution = case when p_data ? 'institution' then p_data ->> 'institution' else institution end,
    university = case when p_data ? 'university' then p_data ->> 'university' else university end,
    batch_id = case when p_data ? 'batch_id' then nullif(p_data ->> 'batch_id', '')::uuid else batch_id end,
    current_posting = case when p_data ? 'current_posting' then p_data ->> 'current_posting' else current_posting end,
    pg_year_override = case when p_data ? 'pg_year' then null else pg_year_override end
  where user_id = p_student;

  if v_pg_year is not null then
    select * into v_enrol from public.programme_enrolments where student_id = p_student;
    v_dur := coalesce(v_enrol.duration_months, (select programme_duration_months from public.institution_settings where id = 1), 36);
    if v_enrol.id is null then
      v_desired_month := least((v_pg_year - 1) * 12 + 1, v_dur);
      insert into public.programme_enrolments (student_id, programme_start_date, duration_months)
      values (p_student, (current_date - ((v_desired_month - 1) || ' months')::interval)::date, v_dur);
    else
      v_prog_month := app.programme_month(v_enrol.programme_start_date, current_date);
      v_cur_month := least(v_prog_month, v_dur);
      v_month_in_year := case when v_cur_month <= 0 then 0 else (v_cur_month - 1) % 12 end;
      v_desired_month := least((v_pg_year - 1) * 12 + 1 + v_month_in_year, v_dur);
      if v_cur_month between 1 and v_dur and v_prog_month = v_cur_month then
        v_new_start := (v_enrol.programme_start_date - ((v_desired_month - v_cur_month) || ' months')::interval)::date;
      else
        v_new_start := (current_date - ((v_desired_month - 1) || ' months')::interval)::date;
      end if;
      update public.programme_enrolments
         set programme_start_date = v_new_start
       where student_id = p_student;
    end if;
  end if;

  perform app.set_audit(null);
end $$;

revoke execute on function app.create_auth_user(text, text) from public, anon, authenticated;
revoke execute on function
  public.add_faculty(text, text, text, text, text, boolean),
  public.remove_faculty(uuid),
  public.update_faculty_profile(uuid, text, text, text, text, boolean),
  public.add_student(text, text, text, text, uuid, date, uuid, text),
  public.remove_student(uuid),
  public.update_student_details(uuid, jsonb)
from public, anon;

grant execute on function
  public.add_faculty(text, text, text, text, text, boolean),
  public.remove_faculty(uuid),
  public.update_faculty_profile(uuid, text, text, text, text, boolean),
  public.add_student(text, text, text, text, uuid, date, uuid, text),
  public.remove_student(uuid),
  public.update_student_details(uuid, jsonb)
to authenticated;
