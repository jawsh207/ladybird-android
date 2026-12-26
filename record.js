"use strict";
// Records what the page does while Speedometer runs, in the test build "Vedalia record3", which hands out its samples as
// navigator.vendorSub. Speedometer itself is unchanged, but for the reports it sent to a local server.
(() => {
    const mark = performance.mark.bind(performance);
    let start = null, timer = null;
    performance.mark = (name, ...rest) => {
        clearTimeout(timer);
        if (start === null) {
            void navigator.vendorSub; // Starts the recording.
            start = performance.now();
        }
        const result = mark(name, ...rest);
        // The last iteration is the one no other follows.
        if (/^iteration-.*end$/.test(name)) timer = setTimeout(finish, 2000);
        return result;
    };
    function finish() {
        const before = performance.now(), text = navigator.vendorSub, after = performance.now();
        const box = document.createElement("p");
        box.style = "position:fixed;top:0;left:0;right:0;margin:0;padding:24px;background:#fff;color:#000;font:32px sans-serif;z-index:9";
        document.body.append(box);
        if (!text) { box.textContent = "No recording. Open this page in Vedalia record3."; return; }
        const marks = performance.getEntriesByType("measure").filter(m => m.startTime >= start).map(m => [m.name, m.startTime, m.duration]);
        const head = JSON.stringify({ start, before, after, score: document.getElementById("result-number")?.textContent, agent: navigator.userAgent, marks });
        const link = document.createElement("a");
        link.href = URL.createObjectURL(new Blob([head + "\n" + text], { type: "text/plain" }));
        link.download = "vedalia-speedometer.txt"; link.textContent = "Save the recording"; link.style.color = "#00c";
        box.append("Done. ", link);
    }
})();
