// Zeitwürfel – Gehäuse (OpenSCAD)
//
// Teile:
//   teil = "unterteil"  – Würfel mit 5 Fensterseiten, Lichtkammern, Boden und Schraubdomen
//   teil = "deckel"     – obere Seite mit Fenster und Lichtkammer
//   teil = "fenster"    – Streuscheibe (6x drucken, weiß/natur PETG oder PLA)
//   teil = "einsatz"    – Ablage für den Akku über der Elektronik
//   teil = "alles"      – Vorschau zusammengebaut
//
// Druck: Unterteil + Deckel in Schwarz (lichtdicht!), Fenster in Weiß.
// 0,2 mm Schicht, 3 Wände, Unterteil mit der offenen Seite nach oben, ohne Stützen.

teil = "alles";
fenster_text = "1";      // Beschriftung der Streuscheibe (leer = ohne)

A   = 72;     // Kantenlänge
r   = 5;      // Kantenrundung
w   = 2.4;    // Wandstärke
W   = 36;     // Fensteröffnung (Licht)
R   = 40;     // Falz für die Streuscheibe
rd  = 1.6;    // Falztiefe = Dicke der Streuscheibe
cd  = 6;      // Tiefe der Lichtkammer (Abstand LED – Scheibe)
cw  = 1.2;    // Wand der Lichtkammer
bp  = 1.2;    // Rückwand der Lichtkammer (hier klebt die LED)
spiel = 0.25; // Passungsspiel
schraube = 2.5; // Kernloch für M3-Blechschraube bzw. 2,5 für M2.5-Gewindeeinsatz weglassen

boden = w + cd + bp;     // Oberkante des Innenbodens
dom   = 7;               // Schraubdom-Durchmesser
dompos = w + dom / 2;    // Lage der Dome von außen

$fn = 48;

// ---------------------------------------------------------------- Grundformen
module rundwuerfel() {
  hull() for (x = [r, A - r], y = [r, A - r], z = [r, A - r])
    translate([x, y, z]) sphere(r = r, $fn = 32);
}

// Alle Seiten-Features werden für die Unterseite (z = 0) beschrieben und dann gedreht
module auf_seite(s) {
  c = [A / 2, A / 2, A / 2];
  rot = [[0, 0, 0], [180, 0, 0], [90, 0, 0], [-90, 0, 0], [0, 90, 0], [0, -90, 0]][s];
  translate(c) rotate(rot) translate(-c) children();
}

module fenster_ausschnitt() {
  translate([(A - W) / 2, (A - W) / 2, -1]) cube([W, W, w + 2]);
  translate([(A - R) / 2, (A - R) / 2, -1]) cube([R, R, rd + 1]);
}

module lichtkammer() {
  o = (A - W) / 2 - cw;
  difference() {
    translate([o, o, w - 0.01]) cube([W + 2 * cw, W + 2 * cw, cd + bp]);
    translate([(A - W) / 2, (A - W) / 2, w - 0.1]) cube([W, W, cd + 0.1]);
    translate([A / 2, A / 2, 0]) cylinder(d = 5, h = A / 2);   // Kabeldurchführung
  }
}

// ---------------------------------------------------------------- Unterteil
// Seiten: 0 = unten, 2/3/4/5 = rundum. Seite 1 (oben) ist der Deckel.
module unterteil() {
  difference() {
    union() {
      difference() {
        intersection() {
          rundwuerfel();
          cube([A, A, A - w]);
        }
        translate([w, w, w]) cube([A - 2 * w, A - 2 * w, A]);
      }
      // Lichtkammern an den Seitenwänden
      for (s = [2, 3, 4, 5]) auf_seite(s) lichtkammer();
      // massiver Innenboden über der unteren Lichtkammer
      translate([w - 0.01, w - 0.01, w - 0.01]) cube([A - 2 * w + 0.02, A - 2 * w + 0.02, cd + bp]);
      // Schraubdome in den Ecken
      for (x = [dompos, A - dompos], y = [dompos, A - dompos])
        translate([x, y, w]) cylinder(d = dom, h = A - 2 * w);
    }
    for (s = [0, 2, 3, 4, 5]) auf_seite(s) fenster_ausschnitt();
    // untere Lichtkammer aus dem Boden aushöhlen
    translate([(A - W) / 2, (A - W) / 2, w - 0.1]) cube([W, W, cd + 0.1]);
    translate([A / 2, A / 2, 0]) cylinder(d = 5, h = boden + 1);
    // Schraublöcher
    for (x = [dompos, A - dompos], y = [dompos, A - dompos])
      translate([x, y, boden]) cylinder(d = schraube, h = A);
    // USB-C-Buchse des Lademoduls (Vorderseite, direkt über dem Boden)
    usb_z = boden + 1.6 + 1.6;
    translate([A / 2, -1, usb_z]) rotate([-90, 0, 0])
      hull() for (dx = [-3.2, 3.2]) translate([dx, 0, 0]) cylinder(d = 3.6, h = w + 2);
  }
}

// ---------------------------------------------------------------- Deckel
module deckel() {
  difference() {
    union() {
      intersection() {
        rundwuerfel();
        translate([0, 0, A - w]) cube([A, A, w]);
      }
      auf_seite(1) lichtkammer();
      // Zentrierrand innen
      difference() {
        translate([w + spiel, w + spiel, A - w - 3]) cube([A - 2 * (w + spiel), A - 2 * (w + spiel), 3.01]);
        translate([w + spiel + 1.2, w + spiel + 1.2, A - w - 4]) cube([A - 2 * (w + spiel + 1.2), A - 2 * (w + spiel + 1.2), 5]);
        for (x = [dompos, A - dompos], y = [dompos, A - dompos])
          translate([x, y, A - w - 5]) cylinder(d = dom + 1, h = 6);
      }
    }
    auf_seite(1) fenster_ausschnitt();
    for (x = [dompos, A - dompos], y = [dompos, A - dompos]) {
      translate([x, y, A - w - 1]) cylinder(d = 3.3, h = w + 2);
      translate([x, y, A - 1.7]) cylinder(d1 = 3.3, d2 = 6.4, h = 1.71);   // Senkkopf
    }
  }
}

// ---------------------------------------------------------------- Streuscheibe
module fenster() {
  s = R - 2 * spiel;
  difference() {
    cube([s, s, rd]);
    if (fenster_text != "")
      translate([s / 2, s / 2, -0.01]) mirror([1, 0, 0])
        linear_extrude(0.5) text(fenster_text, size = 16, halign = "center", valign = "center",
                                 font = "Liberation Sans:style=Bold");
  }
}

// ---------------------------------------------------------------- Akku-Ablage
module einsatz() {
  P = A - 2 * boden - 2;   // passt zwischen die Lichtkammern
  bein = 11;               // Platz für ESP32, Sensor und Lademodul darunter
  difference() {
    union() {
      translate([0, 0, bein]) cube([P, P, 2]);
      for (x = [0, P - 5], y = [0, P - 5]) cube([5, 5, bein + 1]);
      // Rand gegen Verrutschen des Akkus
      translate([0, 0, bein]) difference() {
        cube([P, P, 5]);
        translate([2, 2, -1]) cube([P - 4, P - 4, 7]);
      }
    }
    translate([P / 2, P / 2, 0]) cylinder(d = 12, h = 30);   // Kabel
    for (x = [P / 2 - 15, P / 2 + 15])                         // Schlitze für Klettband
      translate([x - 1.5, 8, bein - 1]) cube([3, P - 16, 4]);
  }
}

// ---------------------------------------------------------------- Auswahl
if (teil == "unterteil") unterteil();
else if (teil == "deckel") translate([0, 0, A]) rotate([180, 0, 0]) deckel();   // Außenseite unten
else if (teil == "fenster") fenster();
else if (teil == "einsatz") einsatz();
else {
  color("#222") unterteil();
  color("#333") translate([0, 0, 12]) deckel();
  P = A - 2 * boden - 2;
  color("#888") translate([boden + 1, boden + 1, boden]) einsatz();
  color("white", 0.8) for (s = [0, 2, 3, 4, 5]) auf_seite(s)
    translate([(A - R) / 2 + spiel, (A - R) / 2 + spiel, 0]) cube([R - 2 * spiel, R - 2 * spiel, rd]);
}
