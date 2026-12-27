// Private, offline rasterizer. No transcript HTML or JavaScript bridge.
"use strict";
window.MathJax = {
    startup: {typeset: false},
    options: {enableMenu: false},
    tex: {packages: ["base", "ams", "newcommand", "boldsymbol", "color", "physics"],
          maxBuffer: 12000, maxMacros: 500},
    svg: {fontCache: "none"}
};

const libraries = {};
function load(name) {
    if (!libraries[name]) libraries[name] = new Promise((resolve, reject) => {
        const script = document.createElement("script");
        script.onload = resolve;
        script.onerror = reject;
        script.src = name + ".js";
        document.head.appendChild(script);
    });
    return libraries[name];
}

async function draw(kind, source) {
    const diagram = kind === "mermaid";
    let svg;
    if (diagram) {
        // A diagram cannot override the app's configuration.
        if (/^\s*---|%%\s*\{/m.test(source)) throw Error("Diagram configuration");
        await load("mermaid");
        mermaid.initialize({startOnLoad:false, securityLevel:"strict", htmlLabels:false,
            suppressErrorRendering:true, maxEdges:250, maxTextSize:12000,
            flowchart:{htmlLabels:false}});
        const result = await mermaid.render("diagram", source);
        svg = new DOMParser().parseFromString(result.svg, "image/svg+xml").documentElement;
    } else {
        await load("mathjax");
        await MathJax.startup.promise;
        MathJax.texReset();
        const node = MathJax.tex2svg(source, {display:kind !== "inline"});
        svg = node.querySelector("svg");
        if (!svg || svg.querySelector('[data-mml-node="merror"],[data-mjx-error]'))
            throw Error("Invalid math");
        svg.style.color = "#edf4fa";
    }
    if (svg.localName !== "svg" || svg.querySelector("foreignObject,script,image,iframe"))
        throw Error("Unsupported drawing");
    const box = svg.viewBox.baseVal;
    const width = box.width, height = box.height;
    if (!(width > 0 && height > 0)) throw Error("Empty drawing");
    // MathJax uses 1,000 SVG units per em. Reserve a little room for strokes.
    const inline = kind === "inline";
    const maxPixels = inline ? 140000 : 1500000;
    const scale = Math.min(diagram ? 2.5 : 0.075, 3000/Math.max(width,height),
                           Math.sqrt(maxPixels/(width*height)));
    const w = Math.ceil(width*scale), h = Math.ceil(height*scale);
    svg.style.maxWidth = "none";
    svg.setAttribute("width", w);
    svg.setAttribute("height", h);
    const img = new Image();
    const ready = new Promise((resolve,reject) => {img.onload = resolve; img.onerror = reject;});
    img.src = "data:image/svg+xml;charset=utf-8," + encodeURIComponent(new XMLSerializer().serializeToString(svg));
    await ready;
    const canvas = document.createElement("canvas");
    canvas.width = w+8;
    canvas.height = h+8;
    const ctx = canvas.getContext("2d");
    if (diagram) {
        ctx.fillStyle = "white";
        ctx.fillRect(0,0,canvas.width,canvas.height);
    }
    ctx.drawImage(img,4,4,w,h);
    const data = canvas.toDataURL("image/png").split(",")[1];
    if (!data || data.length > 1600000) throw Error("Large drawing");
    return {data, em:1000*scale, baseline:4-box.y*scale};
}

window.answer = null;
function typeset(kind, source) {
    window.answer = null;
    draw(kind,source).then(result => {window.answer=result;}, () => {window.answer=false;});
}
