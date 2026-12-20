// Supabase Edge Function: send-welcome-email
//
// Sends a welcome email containing the new student/faculty username and password created by the HOD.
// Secrets:
// - SUPABASE_URL, SUPABASE_ANON_KEY, SUPABASE_SERVICE_ROLE_KEY (injected automatically)
// - RESEND_API_KEY (optional; when present, sends via Resend HTTPS API)
// - MAIL_FROM (optional sender address, defaults to onboarding@resend.dev)
import { createClient } from 'npm:@supabase/supabase-js@2';
import nodemailer from 'npm:nodemailer@6';

const cors = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'authorization, x-client-info, apikey, content-type',
  'Access-Control-Allow-Methods': 'POST, OPTIONS',
};

const reply = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: { ...cors, 'Content-Type': 'application/json' } });

const escapeHtml = (value: string) =>
  value
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;')
    .replaceAll("'", '&#39;');

Deno.serve(async (req) => {
  if (req.method === 'OPTIONS') return new Response('ok', { headers: cors });
  if (req.method !== 'POST') return reply(405, { message: 'Method not allowed' });

  const url = Deno.env.get('SUPABASE_URL');
  const anon = Deno.env.get('SUPABASE_ANON_KEY');
  const service = Deno.env.get('SUPABASE_SERVICE_ROLE_KEY');
  if (!url || !anon || !service) return reply(500, { message: 'Function is not configured' });

  const authHeader = req.headers.get('Authorization') ?? '';
  if (!authHeader.startsWith('Bearer ')) return reply(401, { message: 'Not signed in' });

  let payload: {
    to_email?: string;
    full_name?: string;
    role?: string;
    password?: string;
    subject?: string;
    body?: string;
  };
  try {
    payload = await req.json();
  } catch {
    return reply(400, { message: 'Invalid JSON body' });
  }

  const toEmail = payload.to_email?.trim().toLowerCase() ?? '';
  const fullName = payload.full_name?.trim() ?? '';
  const password = payload.password ?? '';
  const roleLabel = payload.role === 'FACULTY' ? 'Faculty' : 'PG Student';
  if (!toEmail || !/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(toEmail)) {
    return reply(422, { message: 'Valid to_email is required' });
  }
  if (!fullName || !password) {
    return reply(422, { message: 'full_name and password are required' });
  }

  const asCaller = createClient(url, anon, {
    global: { headers: { Authorization: authHeader } },
    auth: { persistSession: false },
  });
  const { data: userData, error: userError } = await asCaller.auth.getUser();
  if (userError || !userData?.user) return reply(401, { message: 'Session expired. Please sign in again.' });

  const admin = createClient(url, service, { auth: { persistSession: false, autoRefreshToken: false } });
  const { data: profile } = await admin.from('profiles').select('role, active').eq('id', userData.user.id).maybeSingle();
  if (!profile || profile.role !== 'HOD' || !profile.active) {
    return reply(403, { message: 'Only the HOD can send onboarding emails' });
  }

  const { data: settings } = await admin
    .from('institution_settings')
    .select('institution_name, department_name')
    .eq('id', 1)
    .maybeSingle();

  const scopeParts = [settings?.department_name, settings?.institution_name].filter(Boolean);
  const scope = scopeParts.length ? ` (${scopeParts.join(', ')})` : '';
  const subject = payload.subject?.trim() || `Your PG Logbook Login Credentials (${roleLabel})`;
  const textBody =
    payload.body?.trim() ||
    [
      `Hello ${fullName},`,
      '',
      `Welcome to the MD Pediatrics PG Logbook${scope}. Your ${roleLabel} account has been created by the Head of Department.`,
      '',
      'Login credentials:',
      `Username (Email): ${toEmail}`,
      `Password: ${password}`,
      '',
      'Please open the PG Logbook app and sign in using the username and password above. We recommend updating your password after your first sign-in.',
      '',
      'Regards,',
      'Head of Department',
    ].join('\n');

  const htmlBody = `
    <div style="font-family: sans-serif; line-height: 1.5; color: #1f2937;">
      <p>Hello ${escapeHtml(fullName)},</p>
      <p>Welcome to the MD Pediatrics PG Logbook${escapeHtml(scope)}. Your <strong>${escapeHtml(roleLabel)}</strong> account has been created by the Head of Department.</p>
      <div style="background: #f3f4f6; padding: 12px 16px; border-radius: 8px; margin: 16px 0;">
        <div><strong>Username (Email):</strong> ${escapeHtml(toEmail)}</div>
        <div><strong>Password:</strong> ${escapeHtml(password)}</div>
      </div>
      <p>Please open the PG Logbook app and sign in using these credentials. We recommend updating your password after your first sign-in.</p>
      <p>Regards,<br/>Head of Department</p>
    </div>
  `.trim();

  const mailFrom = Deno.env.get('MAIL_FROM')?.trim() || Deno.env.get('SMTP_USER')?.trim() || 'PG Logbook <onboarding@resend.dev>';
  const smtpHost = Deno.env.get('SMTP_HOST')?.trim();
  const smtpPort = Number(Deno.env.get('SMTP_PORT')?.trim() || '465');
  const smtpUser = Deno.env.get('SMTP_USER')?.trim();
  const smtpPass = Deno.env.get('SMTP_PASS')?.trim();
  const smtpSecure = (Deno.env.get('SMTP_SECURE')?.trim() || (smtpPort === 465 ? 'true' : 'false')).toLowerCase() === 'true';

  if (smtpHost && smtpUser && smtpPass) {
    try {
      const transporter = nodemailer.createTransport({
        host: smtpHost,
        port: smtpPort,
        secure: smtpSecure,
        auth: { user: smtpUser, pass: smtpPass },
      });
      await transporter.sendMail({
        from: mailFrom,
        to: toEmail,
        subject,
        text: textBody,
        html: htmlBody,
      });
      return reply(200, { sent: true, to: toEmail, subject, body: textBody, provider: 'smtp' });
    } catch (err) {
      return reply(200, {
        sent: false,
        to: toEmail,
        subject,
        body: textBody,
        reason: `SMTP error: ${err instanceof Error ? err.message : String(err)}`,
      });
    }
  }

  const resendKey = Deno.env.get('RESEND_API_KEY')?.trim();
  if (!resendKey) {
    return reply(200, {
      sent: false,
      to: toEmail,
      subject,
      body: textBody,
      reason: 'Neither SMTP_* nor RESEND_API_KEY is configured',
    });
  }

  const mailRes = await fetch('https://api.resend.com/emails', {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${resendKey}`,
      'Content-Type': 'application/json',
    },
    body: JSON.stringify({
      from: mailFrom,
      to: [toEmail],
      subject,
      text: textBody,
      html: htmlBody,
    }),
  });

  if (!mailRes.ok) {
    const errText = await mailRes.text().catch(() => '');
    return reply(200, {
      sent: false,
      to: toEmail,
      subject,
      body: textBody,
      reason: `Email provider returned ${mailRes.status}: ${errText}`,
    });
  }

  return reply(200, { sent: true, to: toEmail, subject, body: textBody });
});
