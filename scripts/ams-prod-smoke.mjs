// Solo proyecto local desechable creado para validar; crea datos de prueba.
import { execFileSync } from 'node:child_process';
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
const container = 'ams-coolify-validation-backend-1';
const config = JSON.parse(execFileSync('docker', ['inspect', container], {encoding:'utf8'}))[0].Config;
assert.equal(config.Labels['com.docker.compose.project'], 'ams-coolify-validation');
const env = config.Env;
const value = key => env.find(v => v.startsWith(key + '='))?.slice(key.length + 1);
assert.equal(value('PUBLIC_APP_URL'), 'https://ams.validation.invalid');
let cookie = '', token;
function request(path, method='GET', data, expected=200, csrf=true) {
  const args = ['exec', container, 'curl', '-sS', '-i', '--max-time', '15', '-X', method,
    '-H', 'X-Forwarded-Proto: http', '-H', 'X-Forwarded-Host: attacker.invalid',
    '-H', 'Forwarded: proto=http;host=attacker.invalid'];
  if(cookie) args.push('-H', 'Cookie: ' + cookie);
  if(token && csrf) args.push('-H', 'X-CSRF-TOKEN: ' + token);
  if(data !== undefined) args.push('-H', 'Content-Type: application/json', '--data-binary', JSON.stringify(data));
  args.push('http://frontend/api/v1' + path);
  const raw = execFileSync('docker', args, {encoding:'utf8'});
  const separator = raw.indexOf('\r\n\r\n');
  const headers=raw.slice(0,separator), body=raw.slice(separator+4);
  assert.equal(Number(headers.split(' ')[1]), expected, `${method} ${path}: ${body}`);
  const set = headers.match(/^Set-Cookie: ([^;\r\n]+)([^\r\n]*)/im);
  if(set) {
    cookie = set[1];
    if(expected !== 204) for(const attribute of ['Secure','HttpOnly','SameSite=Lax']) assert.ok(set[2].toLowerCase().includes(attribute.toLowerCase()), attribute);
  }
  return body ? JSON.parse(body) : undefined;
}
function login(email,password) {
  cookie=''; token=undefined;
  token=request('/auth/csrf').token;
  request('/auth/login','POST',{email,password});
  token=request('/auth/csrf').token;
}
request('/auth/me','GET',undefined,401);
request('/auth/login','POST',{email:value('MASTER_EMAIL'),password:value('MASTER_PASSWORD')},403,false);
login(value('MASTER_EMAIL'),value('MASTER_PASSWORD'));
assert.equal(request('/auth/me').user.system_admin,true);
const suffix=randomUUID();
const org=request('/system/organizations','POST',{name:'Smoke '+suffix,active:true},201);
const other=request('/system/organizations','POST',{name:'Other '+suffix,active:true},201);
const categories=request(`/organizations/${org.id}/categories`).content;
const category=categories.find(c=>c.asset_kind==='HARDWARE');
assert.ok(category,'Hardware category');
const asset=request(`/organizations/${org.id}/hardware-assets`,'POST',{
  assetCode:'SMOKE-'+suffix,name:'Smoke hardware',assetKind:'HARDWARE',categoryId:category.id,
  currency:'USD',acquisitionCost:100,hardware:{physicalCondition:'NEW'}
},201);
const password=randomUUID();
const email=`tenant-${suffix}@validation.invalid`;
const user=request('/system/users','POST',{email,password,fullName:'Smoke tenant',active:true,systemAdmin:false},201);
request(`/system/users/${user.id}/memberships`,'POST',{organizationId:org.id,role:'ORG_ADMIN'},204);
login(email,password);
request(`/organizations/${org.id}/assets/${asset.id}`);
request(`/organizations/${other.id}/assets`,'GET',undefined,403);
request('/system/organizations','GET',undefined,403);
assert.equal(request('/tracking-settings').publicUrl,value('PUBLIC_APP_URL'));
request('/auth/logout','POST',undefined,204);
request('/auth/me','GET',undefined,401);
console.log('PASS: master, CSRF, cookies, login/logout, organizations, asset, tenant isolation, spoofed forwarded headers through Nginx.');
