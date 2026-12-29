'use strict';
// Keeps the page up to date: the server names each new version, and the page then asks for itself again.
// If nothing on it has changed, the answer is a short "304 Not Modified".
let wanted = 0;
let loading = false;

const state = document.getElementById('state');

async function load() {
	if (loading) {
		return;
	}
	loading = true;
	const asked = wanted;
	let retry = false;
	try {
		const answer = await fetch(location.href, { cache: 'no-cache' });
		// With several web servers, another one than that of the events can still have an older version.
		retry = Number(answer.headers.get('X-Model-Version')) < asked;
		if (!retry && (answer.ok || answer.status === 404)) {
			const page = new DOMParser().parseFromString(await answer.text(), 'text/html');
			document.querySelector('main').replaceWith(page.querySelector('main'));
			document.title = page.title;
		}
	} catch (failure) {
		retry = true;
	}
	loading = false;
	if (retry) {
		setTimeout(load, 1000);
	} else if (wanted > asked) {
		load();
	}
}

const events = new EventSource('/events');
events.addEventListener('state', event => {
	const now = JSON.parse(event.data);
	state.classList.toggle('old', !now.current);
	state.textContent = now.current ? `Version ${now.version}, up to date`
		: `Version ${now.version}. The main server can't be reached, so this may be out of date.`;
	// after a restore on the main server, the version can be lower than before
	if (now.version !== wanted) {
		wanted = now.version;
		load();
	}
});
events.onerror = () => {
	state.classList.add('old');
	state.textContent = 'No connection. This page may be out of date.';
};
