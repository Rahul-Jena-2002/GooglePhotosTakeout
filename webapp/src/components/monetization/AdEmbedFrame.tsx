export function AdEmbedFrame({ markup, title }: { markup: string; title: string }) {
  return (
    <iframe
      title={title}
      srcDoc={markup}
      sandbox="allow-scripts allow-popups"
      referrerPolicy="no-referrer"
      loading="lazy"
      className="w-full h-32 border-0"
    />
  );
}
