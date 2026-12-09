const sampleShoes = [
  {
    id: "sample-runner-red",
    name: "Red Street Runner",
    category: "Sample sneaker",
    description: "A bold low-top sneaker concept with a bright red finish.",
    image: "https://images.unsplash.com/photo-1542291026-7eec264c27ff?w=900&auto=format&fit=crop&q=85",
    gallery: [
      "https://images.unsplash.com/photo-1542291026-7eec264c27ff?w=1200&auto=format&fit=crop&q=90",
      "https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=85"
    ]
  },
  {
    id: "sample-white-trainer",
    name: "White Everyday Trainer",
    category: "Sample sneaker",
    description: "A clean everyday trainer concept in a light neutral colourway.",
    image: "https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=900&auto=format&fit=crop&q=85",
    gallery: [
      "https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=1200&auto=format&fit=crop&q=90",
      "https://images.unsplash.com/photo-1549298916-b41d501d3772?w=1200&auto=format&fit=crop&q=85"
    ]
  },
  {
    id: "sample-classic-sport",
    name: "Classic Sport Low",
    category: "Sample sneaker",
    description: "A sporty low-profile shoe concept for casual outfits.",
    image: "https://images.unsplash.com/photo-1549298916-b41d501d3772?w=900&auto=format&fit=crop&q=85",
    gallery: [
      "https://images.unsplash.com/photo-1549298916-b41d501d3772?w=1200&auto=format&fit=crop&q=90",
      "https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=85"
    ]
  },
  {
    id: "sample-casual-runner",
    name: "Casual Runner",
    category: "Sample sneaker",
    description: "A versatile running-inspired shoe concept.",
    image: "https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=900&auto=format&fit=crop&q=85",
    gallery: [
      "https://images.unsplash.com/photo-1495555961986-6d4c1ecb7be3?w=1200&auto=format&fit=crop&q=90",
      "https://images.unsplash.com/photo-1600185365483-26d7a4cc7519?w=1200&auto=format&fit=crop&q=85"
    ]
  }
];

export default function handler(req, res) {
  if (req.method !== "GET") {
    return res.status(405).json({ error: "Use GET to view the sample catalogue." });
  }
  const query = String(req.query?.q || "shoes").slice(0, 40);
  if (!/shoe|boot|sneaker/i.test(query)) {
    return res.status(200).json({ source: "ATLAS sample catalogue", products: [] });
  }
  return res.status(200).json({
    source: "ATLAS sample catalogue",
    isSample: true,
    notice: "These are illustrative sample items, not live marketplace listings. No seller or price is being represented.",
    products: sampleShoes
  });
}
