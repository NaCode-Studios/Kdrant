// The version selector of the API reference. Every page of every version loads this one file, so a version
// published years ago offers the ones that came after it without being built again.
(async () => {
  const root = new URL(".", document.currentScript.src);
  const versions = await (await fetch(new URL("versions.json", root))).json();
  const [here, ...page] = location.pathname.slice(root.pathname.length).split("/");
  const shown = here === "latest" ? versions[0].path : here;

  const select = document.createElement("select");
  select.className = "kd-versions";
  select.setAttribute("aria-label", "Version");
  versions.forEach(({ version, path }, index) => {
    const name = index === 0 ? `${version} (latest)` : version;
    select.add(new Option(name, path, false, path === shown));
  });

  // The same page in the other version, or its front page where that version had no such page.
  select.addEventListener("change", async () => {
    const set = new URL(`${select.selectedIndex === 0 ? "latest" : select.value}/`, root);
    const same = new URL(page.join("/"), set);
    const found = await fetch(same, { method: "HEAD" }).then((answer) => answer.ok, () => false);
    location.href = found ? same : set;
  });

  (document.getElementById("library-version") ?? document.body).prepend(select);
})();
