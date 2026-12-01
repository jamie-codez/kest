import type { Metadata } from "next";
import "./globals.css";

export const metadata: Metadata = {
  title: "API reference",
  description: "Endpoints, models and guides for this API.",
};

// Runs before the first paint so a dark page never flashes white. It reads the reader's choice,
// or the default the developer set in the theme (the kest-config block the server writes into <head>).
const THEME_INIT = `(function(){try{var c=document.getElementById('kest-config');var m=(c&&JSON.parse(c.textContent).mode)||'system';var s=localStorage.getItem('kest.docs.theme');if(s==='light'||s==='dark'||s==='system')m=s;var d=m==='dark'||(m==='system'&&window.matchMedia('(prefers-color-scheme: dark)').matches);document.documentElement.classList.toggle('dark',d);}catch(e){}})();`;

export default function RootLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="en" suppressHydrationWarning>
      <body className="min-h-screen bg-background font-sans text-foreground antialiased">
        <script dangerouslySetInnerHTML={{ __html: THEME_INIT }} />
        {children}
      </body>
    </html>
  );
}
