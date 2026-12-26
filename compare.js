"use strict";
// Runs each round of Speedometer in another of the ways that the test build "Vedalia compare2" offers. Each read of
// navigator.vendorSub hands out the samples of the round before, and goes to the next way.
(() => {
    const mark = performance.mark.bind(performance);
    const names = ["As now", "No frame hand-offs", "Fastest core", "Both"];
    const scores = window.vedaliaScores = [], parts = [];
    let timer = null, started = false;
    // Only the first round of each way keeps what the page did; the others keep the times, cores and clock speeds.
    const seen = new Set();
    function take() {
        const before = performance.now(), text = navigator.vendorSub;
        if (!started) { started = true; return text; }
        const mode = Number(/ mode (-?\d+) /.exec(text)?.[1] ?? -1), warmup = parts.length === 0;
        const full = !warmup && !seen.has(mode);
        if (full) seen.add(mode);
        const body = full ? text : text.split("\n").filter(l => !l.startsWith("m ")).map(l => l.startsWith("samples") ? l : l.split(" ").slice(0, 5).join(" ")).join("\n");
        parts.push({ mode, warmup, before, body });
        return text;
    }
    performance.mark = (name, ...rest) => {
        clearTimeout(timer);
        if (name === "iteration-start") take();
        const result = mark(name, ...rest);
        if (/^iteration-.*end$/.test(name)) timer = setTimeout(finish, 2000);
        return result;
    };
    function finish() {
        const text = take();
        const box = document.createElement("div");
        box.style = "position:fixed;inset:0;margin:0;padding:24px;background:#fff;color:#000;font:32px sans-serif;z-index:9;overflow:auto";
        document.body.append(box);
        if (!text) { box.textContent = "Open this page in Vedalia compare2."; return; }
        const rows = names.map((name, mode) => {
            const own = parts.map((p, i) => [p, scores[i]]).filter(([p]) => !p.warmup && p.mode === mode).map(([, s]) => s);
            const middle = [...own].sort((a, b) => a - b)[own.length >> 1];
            return `<tr><td>${name}<td>${own.map(s => s.toFixed(2)).join("<td>")}<td><b>${middle?.toFixed(2)}</b></tr>`;
        });
        box.innerHTML = `<p>Done. Larger is faster.</p><table cellpadding="12"><tr><th>Way<th>1st<th>2nd<th>3rd<th>Middle</tr>${rows.join("")}</table>`;
        const measures = performance.getEntriesByType("measure").map(m => [m.name, m.startTime, m.duration]);
        const head = JSON.stringify({ scores, agent: navigator.userAgent, marks: measures });
        const link = document.createElement("a");
        link.href = URL.createObjectURL(new Blob([head + "\n" + parts.map(p => `part ${p.mode} ${p.warmup} ${p.before}\n${p.body}`).join("")], { type: "text/plain" }));
        link.download = "vedalia-compare2.txt"; link.textContent = "Save the comparison"; link.style.color = "#00c";
        box.append(link);
    }
})();
