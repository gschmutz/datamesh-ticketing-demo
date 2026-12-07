// Person picker: every input marked data-person offers the people that match what has been typed
// (GET /api/persons?q=, at most 20) through its datalist. The value of an option is the username.
document.addEventListener('DOMContentLoaded', () => {
  document.querySelectorAll('input[data-person]').forEach(input => {
    const list = document.getElementById(input.getAttribute('list'));
    let timer;
    const load = () => fetch('/api/persons?q=' + encodeURIComponent(input.value.trim()))
      .then(r => r.ok ? r.json() : [])
      .then(people => list.replaceChildren(...people.map(p => {
        const option = document.createElement('option');
        option.value = p.username;
        option.label = [p.firstName, p.lastName].filter(Boolean).join(' ');
        return option;
      })))
      .catch(() => {});
    input.addEventListener('focus', load);
    input.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(load, 150); });
  });
});
