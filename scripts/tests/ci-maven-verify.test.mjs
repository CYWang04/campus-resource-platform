import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
const root=fileURLToPath(new URL('../../',import.meta.url));
mkdirSync(path.join(root,'.work'),{recursive:true});
function run(mode){
 const folder=mkdtempSync(path.join(root,'.work/ci-maven-test-'));
 try{
  writeFileSync(path.join(folder,'mvn'),`#!/usr/bin/env bash
count=0
[[ ! -f "$CASE_DIR/count" ]] || count=$(cat "$CASE_DIR/count")
count=$((count + 1)); echo "$count" > "$CASE_DIR/count"
printf '%s\\n' "$*" >> "$CASE_DIR/args"
case "$CASE_MODE" in
 success) exit 0;;
 rate-once) [[ "$count" != 1 ]] && exit 0; echo '[FATAL] Could not transfer artifact: HTTP Status: 429'; exit 7;;
 fallback-test) if [[ "$count" == 1 ]]; then echo '[FATAL] HTTP Status: 429'; exit 7; fi; echo '[ERROR] There are test failures'; exit 9;;
 fallback-compile) if [[ "$count" == 1 ]]; then echo '[FATAL] HTTP Status: 429'; exit 7; fi; echo '[ERROR] COMPILATION ERROR'; exit 8;;
 always-rate) echo '[FATAL] HTTP Status: 429'; exit 7;;
 compile) echo '[ERROR] COMPILATION ERROR'; echo 'HTTP Status: 429'; exit 8;;
 test) echo '[ERROR] There are test failures'; echo 'HTTP Status: 429'; exit 9;;
 other) echo '[ERROR] HTTP Status: 503'; exit 10;;
esac
`,{mode:0o755});
  const result=spawnSync('bash',['scripts/ci-maven-verify.sh'],{cwd:root,encoding:'utf8',timeout:10000,env:{...process.env,PATH:folder+path.delimiter+process.env.PATH,CASE_DIR:folder,CASE_MODE:mode,CI_MAVEN_RETRY_DELAY_SECONDS:'0'}});
  const count=Number(readFileSync(path.join(folder,'count'),'utf8'));const args=readFileSync(path.join(folder,'args'),'utf8').trim().split('\n');assert.equal(args[0],'-U -B -f backend/pom.xml verify');
  const fallback='-U -B -f backend/pom.xml verify --settings '+path.join(root,'.github/maven-central-fallback.xml');
  assert.ok(args.slice(1).every(s=>s===fallback));
  return {status:result.status,count};
 }finally{rmSync(folder,{recursive:true,force:true});}
}
test('successful backend verification executes once',()=>assert.deepEqual(run('success'),{status:0,count:1}));
test('429 retry executes full verify again and can recover',()=>assert.deepEqual(run('rate-once'),{status:0,count:2}));
test('persistent 429 stops after exactly three attempts with failure',()=>assert.deepEqual(run('always-rate'),{status:7,count:3}));
test('compilation failure is not retried even alongside 429',()=>assert.deepEqual(run('compile'),{status:8,count:1}));
test('test failure is not retried even alongside 429',()=>assert.deepEqual(run('test'),{status:9,count:1}));
test('other failures remain failures without retry',()=>assert.deepEqual(run('other'),{status:10,count:1}));

test('test failure after switching mirror still blocks immediately',()=>assert.deepEqual(run('fallback-test'),{status:9,count:2}));
test('compilation failure after switching mirror still blocks immediately',()=>assert.deepEqual(run('fallback-compile'),{status:8,count:2}));

test('Docker build packages the selected module with the shared verified fallback path',()=>{
 const docker=readFileSync(path.join(root,'infra/backend.Dockerfile'),'utf8');
 assert.match(docker,/COPY backend\/ \.\/backend\//);
 assert.match(docker,/COPY scripts\/ci-maven-verify\.sh \.\/scripts\/ci-maven-verify\.sh/);
 assert.match(docker,/COPY \.github\/maven-central-fallback\.xml/);
 assert.match(docker,/RUN --mount=type=cache,target=\/root\/\.m2 bash scripts\/ci-maven-verify\.sh/);
 assert.match(docker,/cp backend\/\$\{MODULE\}\/target\/\$\{MODULE\}-0\.1\.0-SNAPSHOT\.jar \/app\.jar/);
 assert.doesNotMatch(docker,/-DskipTests|-Dmaven\.test\.skip/);
});
