-- =====================================================================
-- 1. Production wording for reference data already deployed:
--    * drop "suggested" from target notes and document titles/descriptions,
--    * remove the advisory footer notes from academic documents,
--    * repair characters lost in the original import ("PS ? PI" -> "PS → PI").
-- 2. HOD can add new competencies and retire / restore existing ones.
-- Fresh installs get the same wording from the regenerated 000006 seed; every
-- statement here is idempotent.
-- =====================================================================

-- ---------------------------------------------------------------- competencies
update public.competencies set progression = replace(progression, ' ? ', ' → ') where progression like '% ? %';

-- ---------------------------------------------------------------- targets
update public.targets
   set notes = replace(replace(replace(replace(replace(notes,
                 'Suggested cumulative exposure', 'Cumulative over three years'),
                 '/year suggested', '/year'),
                 'PS?PI', 'PS → PI'),
                 '?4/year', '≥4/year'),
                 'PS ? PI', 'PS → PI')
 where notes ~ '(Suggested|suggested|PS\?PI|\?4/year|PS \? PI)';

comment on table public.targets is 'Versioned departmental training targets (exposure and procedures).';

-- ---------------------------------------------------------------- documents
update public.academic_documents set title = 'Minimum Clinical Exposure Targets',
       description = 'Cumulative clinical exposure targets over the three-year programme.'
 where code = 'EXPOSURE_TARGETS' and title = 'Suggested Minimum Clinical Exposure Targets';
update public.academic_documents set title = 'Procedure Targets',
       description = 'Cumulative procedure and skill targets over the three-year programme.'
 where code = 'PROCEDURE_TARGETS' and title = 'Suggested Procedure Targets';
update public.academic_documents
   set description = 'Year-wise rotation framework and the month-wise distribution of key activities.'
 where code = 'ROTATION_PLAN' and description like '%suggested%';
-- The HOD can now add competencies, so the description no longer states a fixed count.
update public.academic_documents
   set description = 'The institutional competencies used across logs, assessments and final sign-off.'
 where code = 'COMPETENCY_INDEX' and description = 'The 22 institutional competencies used across logs, assessments and final sign-off.';

-- Republish any document whose live version still carries the advisory wording.
-- The previous version is kept for the audit trail.
do $$
declare
  r record;
  v_content jsonb;
  v_notes jsonb;
  v_section jsonb;
  v_sections jsonb;
begin
  for r in
    select d.id as document_id, d.code, v.version_no, v.content, v.storage_path, v.file_name
      from public.academic_documents d
      join public.document_versions v on v.document_id = d.id and v.published
     where v.content is not null
       and (v.content::text ilike '%suggested%' or v.content::text ilike '%copyrighted%' or v.content::text like '%PS ? PI%')
  loop
    v_content := r.content;

    -- footer notes: keep only the neutral ones
    select coalesce(jsonb_agg(to_jsonb(replace(n #>> '{}', 'PS ? PI', 'PS → PI')) order by ord), '[]'::jsonb) into v_notes
      from jsonb_array_elements(coalesce(v_content -> 'notes', '[]'::jsonb)) with ordinality as e(n, ord)
     where (n #>> '{}') not ilike '%suggested%'
       and (n #>> '{}') not ilike '%copyrighted%'
       and (n #>> '{}') not ilike '%not claimed%';
    v_content := case when jsonb_array_length(v_notes) = 0 then v_content - 'notes'
                      else jsonb_set(v_content, '{notes}', v_notes) end;

    -- guide paragraphs
    if v_content ? 'sections' then
      v_sections := '[]'::jsonb;
      for v_section in select * from jsonb_array_elements(v_content -> 'sections') loop
        if v_section ? 'paragraphs' then
          v_section := jsonb_set(v_section, '{paragraphs}', (
            select coalesce(jsonb_agg(case
                     when (p #>> '{}') ilike 'Suggested case/procedure numbers%'
                       then to_jsonb('Case and procedure targets are set by the department in line with university and NMC requirements, institutional workload and available facilities.'::text)
                     else p end order by ord), '[]'::jsonb)
              from jsonb_array_elements(v_section -> 'paragraphs') with ordinality as e(p, ord)));
        end if;
        v_sections := v_sections || jsonb_build_array(v_section);
      end loop;
      v_content := jsonb_set(v_content, '{sections}', v_sections);
    end if;

    if v_content is distinct from r.content then
      update public.document_versions set published = false where document_id = r.document_id and published;
      insert into public.document_versions (document_id, version_no, content, storage_path, file_name, notes, published, published_at)
      values (r.document_id,
              (select max(version_no) + 1 from public.document_versions where document_id = r.document_id),
              v_content, r.storage_path, r.file_name, 'Wording updated for production use', true, now());
    end if;
  end loop;
end $$;

-- ---------------------------------------------------------------- competency administration
-- Adds a competency to the master index and to the sign-off sheet of every
-- resident who is still in training (active enrolment, no issued certificate).
create or replace function public.add_competency(p_code text, p_title text, p_domain text, p_progression text default null)
returns public.competencies
language plpgsql security definer set search_path = public as $$
declare
  v_code text := upper(btrim(coalesce(p_code, '')));
  v_row public.competencies;
begin
  perform app.require_role('HOD');
  if v_code = '' or v_code !~ '^[A-Z0-9][A-Z0-9._-]{1,31}$' then
    perform app.fail('PT422', 'Code must be 2–32 letters, digits, dots, dashes or underscores');
  end if;
  if nullif(btrim(coalesce(p_title, '')), '') is null or nullif(btrim(coalesce(p_domain, '')), '') is null then
    perform app.fail('PT422', 'Title and domain are required');
  end if;
  if exists (select 1 from public.competencies where code = v_code) then
    perform app.fail('PT409', 'A competency with this code already exists');
  end if;
  perform app.set_audit('COMPETENCY_ADD');
  insert into public.competencies (code, title, domain, progression, sort_order, active)
  values (v_code, btrim(p_title), btrim(p_domain), coalesce(nullif(btrim(p_progression), ''), 'PS → PI'),
          (select coalesce(max(sort_order), 0) + 1 from public.competencies), true)
  returning * into v_row;
  insert into public.competency_signoffs (student_id, competency_code)
  select e.student_id, v_code from public.programme_enrolments e
   where e.status = 'ACTIVE'
     and not exists (select 1 from public.certificates c where c.student_id = e.student_id and c.status = 'ISSUED')
  on conflict do nothing;
  perform app.set_audit(null);
  return v_row;
end $$;

-- Retires (or restores) a competency. Retired competencies disappear from the
-- index and no longer count towards certification; existing sign-offs are kept.
create or replace function public.set_competency_active(p_code text, p_active boolean)
returns public.competencies
language plpgsql security definer set search_path = public as $$
declare
  v_row public.competencies;
begin
  perform app.require_role('HOD');
  perform app.set_audit(case when p_active then 'COMPETENCY_RESTORE' else 'COMPETENCY_RETIRE' end);
  update public.competencies set active = p_active where code = p_code returning * into v_row;
  if v_row.code is null then
    perform app.set_audit(null);
    perform app.fail('PT404', 'Competency not found');
  end if;
  if p_active then
    insert into public.competency_signoffs (student_id, competency_code)
    select e.student_id, p_code from public.programme_enrolments e
     where e.status = 'ACTIVE'
       and not exists (select 1 from public.certificates c where c.student_id = e.student_id and c.status = 'ISSUED')
    on conflict do nothing;
  end if;
  perform app.set_audit(null);
  return v_row;
end $$;

revoke execute on function public.add_competency(text, text, text, text) from public, anon;
revoke execute on function public.set_competency_active(text, boolean) from public, anon;
grant execute on function
  public.add_competency(text, text, text, text),
  public.set_competency_active(text, boolean)
to authenticated;
