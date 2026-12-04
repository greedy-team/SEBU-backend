import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { createHash } from 'node:crypto';

const [goldFile, catalogFile, beforeFile, firstFixFile, afterFile, archiveGoldFile, beforeDir, afterDir,
    liveBeforeFile, liveAfterFile, target] = process.argv.slice(2);
const bytes = path => readFileSync(path);
const read = path => JSON.parse(bytes(path).toString('utf8').replace(/^\uFEFF/, ''));
const digest = path => createHash('sha256').update(bytes(path)).digest('hex');
const gold = read(goldFile);
const archiveGold = read(archiveGoldFile);
const runs = [read(beforeFile), read(firstFixFile), read(afterFile)];
if (new Set(gold.map(q => q.question)).size !== 30 || gold.some(q => archiveGold.some(a => a.question === q.question))) {
    throw Error('Expected 30 new question texts');
}
for (const rows of runs) {
    if (rows.length !== gold.length || rows.some((r,i) => r.id !== gold[i].id || !r.vectorIds.length)) throw Error('Incomplete retrieval');
}
function atK(ids, accepted, k) {
    const top = ids.slice(0,k);
    if (new Set(top).size !== top.length) throw Error('Duplicate lab ID');
    return { hit: top.some(id => accepted.includes(id)), outside: top.filter(id => !accepted.includes(id)).length,
        absent: accepted.filter(id => !top.includes(id)).length, count: top.length };
}
function summary(rows) {
    const topics = rows.filter(r => ['topic','similar'].includes(r.group));
    const totals = { questions: topics.length, hit1: 0, hit3: 0, hit10: 0, outside3: 0, missingAll3: 0, cards3: 0 };
    for (const row of topics) {
        const metric = atK(row.pool, row.accepted, 3);
        totals.hit1 += Number(row.accepted.includes(row.pool[0]));
        totals.hit3 += Number(metric.hit);
        totals.hit10 += Number(atK(row.pool,row.accepted,10).hit);
        totals.outside3 += metric.outside;
        totals.missingAll3 += Number(!metric.hit);
        totals.cards3 += metric.count;
    }
    return totals;
}
const paired = gold.map((q,i) => ({ id:q.id, group:q.group, question:q.question, expected:q.status, accepted:q.accepted,
    before:runs[0][i], firstFix:runs[1][i], after:runs[2][i] }));
const archive = archiveGold.map(q => {
    const values = [beforeDir,afterDir].map(dir => {
        const r = read(join(dir,'live-'+String(q.id).padStart(2,'0')+'.json'));
        if (!r.C || r.id !== q.id) throw Error('Archive incomplete');
        return {status:r.C.status, ids:r.C.matches.map(m => m.laboratoryId)};
    });
    return { id:q.id, group:q.group, accepted:q.accepted, before:values[0], after:values[1] };
});
function archiveSummary(key) {
    const positives = archive.filter(q => q.accepted.length > 0);
    return { outsideCards:archive.reduce((n,q) => n+atK(q[key].ids,q.accepted,3).outside,0),
        cards:archive.reduce((n,q) => n+q[key].ids.length,0), answerable:positives.length,
        missedQuestions:positives.filter(q => !atK(q[key].ids,q.accepted,3).hit).length,
        missedAcceptedIds:positives.reduce((n,q) => n+atK(q[key].ids,q.accepted,3).absent,0) };
}
function liveSummary(path) {
    const rows=read(path);
    const complete=rows.length===gold.length && rows.every((r,i)=>r.id===gold[i].id && r.status && !r.error);
    const counts=complete ? {
        outsideCards:rows.reduce((n,r,i)=>n+atK(r.ids,gold[i].accepted,3).outside,0),
        missedQuestions:rows.filter((r,i)=>gold[i].accepted.length && !atK(r.ids,gold[i].accepted,3).hit).length,
        statusMatches:rows.filter((r,i)=>r.status===gold[i].status).length
    } : null;
    return {rows,completed:rows.filter(r=>r.status && !r.error).length,counts};
}
const output = {goldSha256:digest(goldFile), catalogSha256:digest(catalogFile),
    newQuestions:{mode:'retrieval only; raw question tokens replace Claude plan; local E5; no answer/audit', rows:paired,
        summaries:runs.map(rows => summary(rows.map((r,i) => ({...r,...gold[i]}))))},
    archive:{mode:'same 30 stored decisions from 349ba07; deterministic final filter only',before:archiveSummary('before'),after:archiveSummary('after'),rows:archive},
    freshClaude:{before:liveSummary(liveBeforeFile), after:liveSummary(liveAfterFile)} };
writeFileSync(target,JSON.stringify(output,null,2)+'\n');
console.log(JSON.stringify({retrieval:output.newQuestions.summaries,archive:[output.archive.before,output.archive.after]}));
