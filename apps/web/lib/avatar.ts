/** Query key whose value versions the signed-in person's avatar URL; the photo card invalidates it after a change. */
export const myAvatarKey = (personId: string) => ["avatar", personId] as const;
